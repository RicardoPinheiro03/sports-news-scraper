"""Describes the structure of a page, without its titles or text.

Use it to write XPath rules when a website changes. The output is safe for a public log.
"""

import re
from collections import Counter
from collections.abc import Iterator
from urllib.parse import urljoin, urlsplit

from lxml import html

from sports_news.fetcher import Page
from sports_news.parser import article_data, read_tree
from sports_news.sources import Source


def describe_links(source: Source, page: Page) -> Iterator[str]:
    """Where the links to articles are, and how many the rule finds."""
    tree = read_tree(page)
    chosen = set(tree.xpath(source.article_links))
    places: Counter[tuple[str, bool]] = Counter()
    others: Counter[str] = Counter()
    for link in tree.iter("a"):
        path = urlsplit(urljoin(page.url, link.get("href", ""))).path.rstrip("/")
        if re.fullmatch(source.article_path, path):
            places[(_place(link), link in chosen)] += 1
        else:
            others["/".join(path.split("/")[:2]) or "/"] += 1
    for (place, used), count in places.items():
        yield f"{count:4} links {'used' if used else 'not used'}: {place}"
    yield "other links: " + ", ".join(f"{path} {count}" for path, count in others.most_common(15))


def describe_text(source: Source, page: Page) -> Iterator[str]:
    """Where the text is, and what the rule finds."""
    tree = read_tree(page)
    yield f"fields: {', '.join(sorted(article_data(tree))) or 'none'}"
    for element in tree.xpath(source.content):
        yield f"{len(element.text_content().split()):5} words found by the rule: {_place(element)}"
    for element in tree.iter("div", "section", "article", "main"):
        paragraphs = element.findall("p")
        words = sum(len(p.text_content().split()) for p in paragraphs)
        if words >= 30:
            yield f"{words:5} words in {len(paragraphs)} paragraphs: {_place(element)}"


def _place(element: html.HtmlElement) -> str:
    chain = [element, *element.iterancestors()]
    return " > ".join(_name(e) for e in reversed(chain) if e.tag not in ("html", "body"))


def _name(element: html.HtmlElement) -> str:
    identity = f"#{element.get('id')}" if element.get("id") else ""
    classes = "".join(f".{name}" for name in element.get("class", "").split()[:3])
    return f"{element.tag}{identity}{classes}"
