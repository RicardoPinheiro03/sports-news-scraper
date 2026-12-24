"""The websites, their XPath rules and the club map.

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
    clubs: Mapping[str, str]
    """Club -> address of its news page."""
    article_links: str
    """XPath: the links to articles on a club page."""
    article_path: str
    """Regular expression: the path of an article address."""
    content: str
    """XPath: the element that holds the text of an article."""


# The XPath rules below were written without seeing a real page. Check them in the first live run,
# above all that `article_links` does not take links from side columns with news of other clubs.
SOURCES: Mapping[str, Source] = {
    source.name: source
    for source in (
        Source(
            name="abola",
            newspaper="A Bola",
            approved=True,
            hosts=frozenset({"www.abola.pt", "abola.pt"}),
            clubs={"benfica": "https://www.abola.pt/futebol/benfica-450"},
            article_links="//main//a[@href]",
            article_path=r"/noticias/[^/]+-\d+",
            content="//article",
        ),
        Source(
            name="record",
            newspaper="Record",
            approved=True,
            hosts=frozenset({"www.record.pt", "record.pt"}),
            clubs={
                "benfica": "https://www.record.pt/futebol/futebol-nacional/liga-betclic/benfica"
            },
            article_links="//a[@href]",
            article_path=r"/.+/benfica/detalhe/[^/]+",
            content="//article",
        ),
    )
}


def get_source(name: str) -> Source:
    try:
        return SOURCES[name]
    except KeyError:
        raise UnknownSourceError(f"unknown website: {name}") from None


def club_page(source: Source, club: str) -> str:
    try:
        return source.clubs[club]
    except KeyError:
        raise UnknownSourceError(f"{source.name} has no page for the club: {club}") from None
