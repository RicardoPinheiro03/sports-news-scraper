"""Reads club pages and article pages with XPath."""

import json
import re
from collections.abc import Iterable, Iterator
from datetime import datetime
from typing import Any
from urllib.parse import urlsplit

from lxml import etree, html
from pydantic import ValidationError

from sports_news.errors import BlockedError, ForbiddenUrlError, LayoutError
from sports_news.fetcher import Page
from sports_news.models import Article, remove_control_characters
from sports_news.sources import Source
from sports_news.urls import absolute_url, clean_url

_ARTICLE_TYPES = {"NewsArticle", "Article", "ReportageNewsArticle", "LiveBlogPosting"}
_NOT_TEXT = (
    "script", "style", "noscript", "template", "iframe", "object", "embed", "form", "button",
    "img", "picture", "source", "svg", "video", "audio", "canvas",
)  # fmt: skip


def parse_club_page(source: Source, page: Page, club_url: str) -> dict[str, str]:
    """The articles of one club on its page. `club_url` is the address in the club map."""
    name = urlsplit(club_url).path.rstrip("/").rpartition("/")[2]
    return parse_list(source, page, f"/{name}/" if source.club_in_path else "")


def parse_list(source: Source, page: Page, path_part: str = "") -> dict[str, str]:
    """The articles on a page: clean address -> title in the list ("" when it has none)."""
    articles: dict[str, str] = {}
    tree = read_tree(page)
    for link in _xpath(tree, source.article_links):
        try:
            url = clean_url(absolute_url(page.url, link.get("href", "")))
        except ForbiddenUrlError:
            continue
        if not is_article(source, url) or path_part not in urlsplit(url).path:
            continue
        # A picture and a title often link to the same article. Keep the first real text.
        title = " ".join(link.text_content().split())
        articles[url] = articles.get(url) or title
    if not articles:
        # A CAPTCHA can come with the status 200. Look only at the text that a person sees,
        # because normal pages can load a CAPTCHA script for a form.
        etree.strip_elements(tree, "script", "style", with_tail=False)
        if "captcha" in tree.text_content().lower():
            raise BlockedError(f"{page.url} shows a CAPTCHA")
        raise LayoutError(f"no articles on {page.url}")
    return articles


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
        if re.search("captcha|challenge", urlsplit(page.url).path.lower()):
            raise BlockedError(f"{url} leads to a CAPTCHA")
        raise LayoutError(f"{url} leads to a page that is not an article")
    tree = read_tree(page)
    nodes = article_data(tree)
    if not nodes:
        raise LayoutError(f"no article data on {url}")
    data = nodes[0]
    title = _text(data.get("headline")) or _meta(tree, "og:title")
    if not title:
        raise LayoutError(f"no title on {url}")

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
        try:
            nodes.extend(_items(json.loads(text, strict=False)))
        except (ValueError, RecursionError):
            continue
    return nodes


def _items(data: object) -> Iterator[dict[str, Any]]:
    if isinstance(data, list):
        for entry in data:
            yield from _items(entry)
    elif isinstance(data, dict):
        yield data
        yield from _items(data.get("@graph"))


def _is_premium(article: dict[str, Any], nodes: list[dict[str, Any]]) -> bool | None:
    """Free only when the article says so, and nothing else on the page says the opposite."""
    parts = [part for node in nodes for part in (node, *_items(node.get("hasPart")))]
    if any(_is_closed(part.get("isAccessibleForFree")) for part in parts):
        return True
    return _is_closed(article.get("isAccessibleForFree"))


def _is_closed(is_free: object) -> bool | None:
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
