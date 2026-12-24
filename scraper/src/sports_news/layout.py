"""Describes the structure of a page, without its titles or text.

Use it to write XPath rules when a website changes. The output is safe for a public log.
"""

import re
from collections import Counter
from collections.abc import Iterator
from urllib.parse import urlsplit

from lxml import html

from sports_news.errors import ForbiddenUrlError
from sports_news.fetcher import Page
from sports_news.models import one_line
from sports_news.parser import article_data, read_tree
from sports_news.sources import Source
from sports_news.urls import absolute_url

_TIME = re.compile(r"\b(há|ha) \d+|\b\d+ ?(min|h|horas?|minutos?|m|s)\b|\b\d{1,2}[:h]\d{2}\b", re.I)


def describe_links(source: Source, page: Page) -> Iterator[str]:
    """Where the links to articles are, and how many the rule finds."""
    tree = read_tree(page)
    chosen = set(tree.xpath(source.article_links))
    places: Counter[tuple[str, bool]] = Counter()
    others: Counter[str] = Counter()
    folders: Counter[str] = Counter()
    changing = 0
    for link in tree.iter("a"):
        try:
            path = urlsplit(absolute_url(page.url, link.get("href", ""))).path.rstrip("/")
        except ForbiddenUrlError:
            continue
        if re.fullmatch(source.article_path, path):
            places[(_place(link), link in chosen)] += 1
            if link in chosen:
                folders[path.rpartition("/")[0]] += 1
            changing += link in chosen and bool(_TIME.search(link.text_content()))
        else:
            others["/".join(path.split("/")[:2]) or "/"] += 1
    for (place, used), count in places.items():
        yield f"{count:4} links {'used' if used else 'not used'}: {place}"
    # On a club page of Record, the folder shows the club.
    yield "used links by folder: " + ", ".join(f"{path} {n}" for path, n in folders.items())
    # A text such as "5 minutes ago" changes all the time, so it would look like a new title.
    yield f"{changing:4} used links with a time in their text"
    yield "other links: " + ", ".join(f"{path} {count}" for path, count in others.most_common(15))


def describe_text(source: Source, page: Page) -> Iterator[str]:
    """Where the text is, and what the rule finds."""
    tree = read_tree(page)
    fields = {name for node in article_data(tree) for name in node}
    yield one_line(f"fields: {', '.join(sorted(fields)) or 'none'}")
    for element in tree.xpath(source.content):
        yield f"{len(element.text_content().split()):5} words found by the rule: {_place(element)}"
    for element in tree.iter("div", "section", "article", "main"):
        paragraphs = element.findall("p")
        words = sum(len(p.text_content().split()) for p in paragraphs)
        if words >= 30:
            yield f"{words:5} words in {len(paragraphs)} paragraphs: {_place(element)}"


def _place(element: html.HtmlElement) -> str:
    chain = [element, *element.iterancestors()]
    # One line, so that a page can't start a new line in a log.
    return one_line(" > ".join(_name(e) for e in reversed(chain) if e.tag not in ("html", "body")))


def _name(element: html.HtmlElement) -> str:
    identity = f"#{element.get('id')}" if element.get("id") else ""
    classes = "".join(f".{name}" for name in element.get("class", "").split()[:3])
    return f"{element.tag}{identity}{classes}"
