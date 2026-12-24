"""Reads club pages and article pages with XPath."""

import json
import re
from collections.abc import Iterator
from datetime import datetime
from typing import Any
from urllib.parse import urljoin, urlsplit

from lxml import etree, html
from pydantic import ValidationError

from sports_news.errors import LayoutError
from sports_news.fetcher import Page
from sports_news.models import Article, remove_control_characters
from sports_news.sources import Source
from sports_news.urls import clean_url

_ARTICLE_TYPES = {"NewsArticle", "Article", "ReportageNewsArticle", "LiveBlogPosting"}
_NOT_TEXT = (
    "script", "style", "noscript", "template", "iframe", "object", "embed", "form", "button",
    "img", "picture", "source", "svg", "video", "audio", "canvas",
)  # fmt: skip


def parse_club_page(source: Source, page: Page) -> dict[str, str]:
    """The articles on a club page: clean address -> title in the list ("" when it has none)."""
    articles: dict[str, str] = {}
    for link in _xpath(read_tree(page), source.article_links):
        try:
            url = clean_url(urljoin(page.url, link.get("href", "")))
            parts = urlsplit(url)
        except ValueError:
            continue
        if parts.scheme != "https" or parts.netloc not in source.hosts:
            continue
        if not re.fullmatch(source.article_path, parts.path.rstrip("/")):
            continue
        # A picture and a title often link to the same article. Keep the first real text.
        title = " ".join(link.text_content().split())
        articles[url] = articles.get(url) or title
    if not articles:
        raise LayoutError(f"no articles on {page.url}")
    return articles


def parse_article(source: Source, page: Page, url: str, club: str, seen_at: datetime) -> Article:
    """Read one article page. Only an article that says it is free keeps its text."""
    tree = read_tree(page)
    data = article_data(tree)
    title = _text(data.get("headline")) or _meta(tree, "og:title")
    if not title:
        raise LayoutError(f"no title on {url}")

    premium = _is_premium(data.get("isAccessibleForFree"))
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
            tags=(club,),
            section=_text(data.get("articleSection")) or _meta(tree, "article:section"),
            is_premium=premium,
            published_at=_time(
                _text(data.get("datePublished")) or _meta(tree, "article:published_time")
            ),
            seen_at=seen_at,
            content_raw=content,
        )
    except ValidationError as error:
        raise LayoutError(f"unexpected data on {url}: {error}") from error


def read_tree(page: Page) -> html.HtmlElement:
    parser = html.HTMLParser(encoding=page.charset, no_network=True)
    try:
        return html.document_fromstring(page.body, parser=parser)
    except (etree.ParserError, etree.XMLSyntaxError) as error:
        raise LayoutError(f"{page.url} is not a readable page") from error


def _xpath(tree: html.HtmlElement, path: str) -> list[Any]:
    result = tree.xpath(path)
    return result if isinstance(result, list) else []


def article_data(tree: html.HtmlElement) -> dict[str, Any]:
    """The schema.org description of the article, which news websites write for search engines."""
    for text in _xpath(tree, "//script[@type='application/ld+json']/text()"):
        try:
            data = json.loads(text, strict=False)
        except ValueError:
            continue
        for item in _items(data):
            kind = item.get("@type")
            kinds = kind if isinstance(kind, list) else [kind]
            if any(isinstance(k, str) and k in _ARTICLE_TYPES for k in kinds):
                return item
    return {}


def _items(data: object) -> Iterator[dict[str, Any]]:
    if isinstance(data, list):
        for entry in data:
            yield from _items(entry)
    elif isinstance(data, dict):
        yield data
        yield from _items(data.get("@graph"))


def _is_premium(is_free: object) -> bool | None:
    if isinstance(is_free, str):
        is_free = {"true": True, "false": False}.get(is_free.strip().lower())
    return not is_free if isinstance(is_free, bool) else None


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
    except ValueError as error:
        raise LayoutError(f"unknown time format: {value!r}") from error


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
