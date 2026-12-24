"""The websites and their XPath rules. The club pages are in the club map file.

Keep `approved` equal to docs/SOURCES.md. Only the owner approves a website.
O Jogo has no entry, because its robots.txt forbids automatic tools.
"""

from collections.abc import Mapping
from dataclasses import dataclass

from sports_news.errors import UnknownSourceError


@dataclass(frozen=True)
class Source:
    name: str
    newspaper: str
    approved: bool
    hosts: frozenset[str]
    latest: str
    """The page with the latest news. The club pages are read only when it shows something new."""
    article_links: str
    """XPath: the links to articles on a club page."""
    article_path: str
    """Regular expression: the path of an article address."""
    content: str
    """XPath: the element that holds the text of an article."""


# Checked on the real pages on 2026-12-24. When a layout changes, `sports-news layout` helps to
# find the new rules.
SOURCES: Mapping[str, Source] = {
    source.name: source
    for source in (
        Source(
            name="abola",
            newspaper="A Bola",
            approved=True,
            hosts=frozenset({"www.abola.pt", "abola.pt"}),
            latest="https://www.abola.pt/ultimas-noticias",
            article_links="//main//a[@href]",
            article_path=r"/noticias/[^/]+-\d+",
            content="//section[@id='article_body']",
        ),
        Source(
            name="record",
            newspaper="Record",
            approved=True,
            hosts=frozenset({"www.record.pt", "record.pt"}),
            latest="https://www.record.pt/futebol/futebol-nacional/liga-betclic",
            # The block "noticias_clube" has news of other clubs, and is the same on every page.
            article_links="//article[contains(@class, 'destaques')]"
            "[not(ancestor::section[contains(@class, 'noticias_clube')])]//h2/a[@href]",
            # A live page ("em direto") is not an article: it has no article data.
            article_path=r"/.+/detalhe/(?!\d{8}-.*-em-direto$)[^/]+",
            content="//main//section[contains(@class, 'news-content')]",
        ),
    )
}


def get_source(name: str) -> Source:
    try:
        return SOURCES[name]
    except KeyError:
        raise UnknownSourceError(f"unknown website: {name}") from None
