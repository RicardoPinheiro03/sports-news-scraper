"""Reads club pages and article pages with XPath."""

import json
import logging
import re
from collections.abc import Iterable, Iterator
from datetime import datetime
from typing import Any
from urllib.parse import urlsplit

from lxml import etree, html
from pydantic import ValidationError

from sports_news.errors import BlockedError, ForbiddenUrlError, LayoutError, ScraperError
from sports_news.fetcher import Page
from sports_news.models import Article, remove_control_characters
from sports_news.sources import Source
from sports_news.urls import absolute_url, clean_url

log = logging.getLogger(__name__)

MAX_CAPTCHA_WORDS = 150
_ARTICLE_TYPES = {"NewsArticle", "Article", "ReportageNewsArticle", "LiveBlogPosting"}
_NOT_TEXT = (
    "script", "style", "noscript", "template", "iframe", "object", "embed", "form", "button",
    "img", "picture", "source", "svg", "video", "audio", "canvas",
)  # fmt: skip


def parse_club_page(source: Source, page: Page, club_url: str) -> dict[str, str]:
    """The articles of one club on its page. `club_url` is the address in the club map."""
    if _path(page.url) != _path(club_url):
        # The news on another page can be about other clubs.
        raise _unreadable(page, None, f"{club_url} leads to another page: {page.url}")
    return parse_list(source, page)


def parse_list(source: Source, page: Page) -> dict[str, str]:
    """The articles on a page: clean address -> title in the list ("" when it has none)."""
    articles: dict[str, str] = {}
    tree = read_tree(page)
    for link in _xpath(tree, source.article_links):
        try:
            url = clean_url(absolute_url(page.url, link.get("href", "")), source.hosts)
        except ForbiddenUrlError:
            continue
        if not is_article(source, url):
            continue
        # A picture and a title often link to the same article. Keep the first real text.
        title = " ".join(link.text_content().split())
        articles[url] = articles.get(url) or title
    if not articles:
        raise _unreadable(page, tree, f"no articles on {page.url}")
    return articles


def _path(url: str) -> str:
    return urlsplit(clean_url(url)).path


def _unreadable(page: Page, tree: html.HtmlElement | None, reason: str) -> ScraperError:
    """The error for a page without the expected content: a CAPTCHA, or a changed layout."""
    if re.search(r"captcha|/challenges?(/|$)|/cdn-cgi/", urlsplit(page.url).path.lower()):
        return BlockedError(f"{page.url} is a CAPTCHA")
    # A CAPTCHA can come with the status 200. Look only at the text that a person sees,
    # because normal pages can load a CAPTCHA script for a form. A long page that has the word
    # is not a CAPTCHA: many websites write "protected by reCAPTCHA" at the bottom.
    if tree is None:
        if not page.body.strip():
            return LayoutError(reason)
        tree = read_tree(page)
    etree.strip_elements(tree, "script", "style", with_tail=False)
    words = tree.text_content().lower().split()
    if len(words) <= MAX_CAPTCHA_WORDS and any("captcha" in word for word in words):
        return BlockedError(f"{page.url} shows a CAPTCHA")
    return LayoutError(reason)


def is_article(source: Source, url: str) -> bool:
    parts = urlsplit(url)
    if parts.scheme != "https" or parts.netloc not in source.hosts:
        return False
    return re.fullmatch(source.article_path, parts.path.rstrip("/")) is not None


def parse_article(
    source: Source, page: Page, url: str, clubs: Iterable[str], seen_at: datetime
) -> Article:
    """Read one article page. Only an article that says it is free keeps its text."""
    if not is_article(source, page.url):
        raise _unreadable(page, None, f"{url} leads to a page that is not an article")
    tree = read_tree(page)
    nodes = article_data(tree)
    if not nodes:
        raise _unreadable(page, tree, f"no article data on {url}")
    data = nodes[0]
    title = _text(data.get("headline")) or _meta(tree, "og:title")
    if not title:
        raise _unreadable(page, tree, f"no title on {url}")

    premium = _is_premium(nodes[0], page_data(tree))
    content = None
    if premium is False:
        content = _content(tree, source.content)
        if content is None:
            raise LayoutError(f"no text in the free article {url}")

    try:
        return Article(
            newspaper=source.newspaper,
            website=source.name,
            url=url,
            title_raw=title,
            tags=tuple(sorted(clubs)),
            section=_text(data.get("articleSection")) or _meta(tree, "article:section"),
            is_premium=premium,
            published_at=_time(
                _text(data.get("datePublished")) or _meta(tree, "article:published_time")
            ),
            seen_at=seen_at,
            content_raw=content,
        )
    except ValidationError as error:
        # The error itself holds text of the page, and logs can be public.
        fields = {str(e["loc"][0]) for e in error.errors(include_input=False) if e["loc"]}
        raise LayoutError(f"unexpected data on {url}: {', '.join(sorted(fields))}") from None


def read_tree(page: Page) -> html.HtmlElement:
    parser = html.HTMLParser(encoding=page.charset, no_network=True)
    try:
        return html.document_fromstring(page.body, parser=parser)
    except (etree.ParserError, etree.XMLSyntaxError) as error:
        raise LayoutError(f"{page.url} is not a readable page") from error


def _xpath(tree: html.HtmlElement, path: str) -> list[Any]:
    result = tree.xpath(path)
    return result if isinstance(result, list) else []


def article_data(tree: html.HtmlElement) -> list[dict[str, Any]]:
    """The descriptions of the article itself. The first one is the main one."""
    nodes = []
    for item in page_data(tree):
        kind = item.get("@type")
        kinds = kind if isinstance(kind, list) else [kind]
        if any(isinstance(k, str) and k in _ARTICLE_TYPES for k in kinds):
            nodes.append(item)
    return nodes


def page_data(tree: html.HtmlElement) -> list[dict[str, Any]]:
    """The schema.org descriptions that news websites write for search engines."""
    nodes: list[dict[str, Any]] = []
    for text in _xpath(tree, "//script[@type='application/ld+json']/text()"):
        if not text.strip():
            continue
        try:
            nodes.extend(_items(json.loads(text, strict=False)))
        except (ValueError, RecursionError):
            # We can't see if this part says "not free". So say that we don't know.
            log.warning("a part of the article data is unreadable, so no text is kept")
            nodes.append({"isAccessibleForFree": None})
    return nodes


def _items(data: object) -> Iterator[dict[str, Any]]:
    if isinstance(data, list):
        for entry in data:
            yield from _items(entry)
    elif isinstance(data, dict):
        yield data
        yield from _items(data.get("@graph"))


def _is_premium(article: dict[str, Any], nodes: list[dict[str, Any]]) -> bool | None:
    """Free only when the article says so, and nothing else on the page says the opposite.

    None means that we don't know. Then the text is not kept.
    """
    answers = [_is_free(value) for value in _all_values(nodes, "isAccessibleForFree")]
    if False in answers:
        return True
    if None in answers or "isAccessibleForFree" not in article:
        return None
    return False


def _all_values(data: object, key: str) -> Iterator[object]:
    """Each value of `key`, at any depth. No recursion, because a page can be very deep."""
    waiting = [data]
    while waiting:
        item = waiting.pop()
        if isinstance(item, dict):
            if key in item:
                yield item[key]
            waiting.extend(item.values())
        elif isinstance(item, list):
            waiting.extend(item)


def _is_free(value: object) -> bool | None:
    """Read `true`, "True" or "https://schema.org/True". None means an unknown value."""
    if isinstance(value, str):
        word = re.sub(r"^(https?://(www\.)?schema\.org/|schema:)", "", value.strip().lower())
        return {"true": True, "false": False}.get(word)
    if isinstance(value, bool):
        return value
    # Some websites write 0 for "false". Any other number is not clear enough to keep a text.
    return False if isinstance(value, int | float) and value == 0 else None


def _text(value: object) -> str | None:
    if isinstance(value, list):
        value = value[0] if value else None
    return value.strip() or None if isinstance(value, str) else None


def _meta(tree: html.HtmlElement, name: str) -> str | None:
    return _text(_xpath(tree, f"//meta[@property='{name}']/@content"))


def _time(value: str | None) -> datetime | None:
    if value is None:
        return None
    try:
        return datetime.fromisoformat(value)
    except ValueError:
        raise LayoutError("unknown time format") from None


def _content(tree: html.HtmlElement, path: str) -> str | None:
    """The HTML of the article part, without scripts and images."""
    found = _xpath(tree, path)
    if not found:
        return None
    element = found[0]
    etree.strip_elements(element, etree.Comment, *_NOT_TEXT, with_tail=False)
    if not element.text_content().strip():
        return None
    return remove_control_characters(html.tostring(element, encoding="unicode", with_tail=False))
