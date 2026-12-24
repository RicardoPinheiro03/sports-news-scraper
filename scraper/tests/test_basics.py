import json
import re
from datetime import UTC, datetime
from pathlib import Path

import pytest
from pydantic import BaseModel

from sports_news.cli import main
from sports_news.models import Article, CheckReport
from sports_news.robots import Robots
from sports_news.sources import SOURCES
from sports_news.urls import clean_url

SEEN = datetime(2026, 7, 1, tzinfo=UTC)


@pytest.mark.parametrize(
    ("url", "expected"),
    [
        ("https://WWW.abola.pt/Noticias/a-1", "https://www.abola.pt/Noticias/a-1"),
        (
            "https://a.pt/x?utm_source=b&id=3&fbclid=9&gclid=8&ref=Benfica_Lista#topo",
            "https://a.pt/x?id=3",
        ),
    ],
)
def test_clean_url(url: str, expected: str) -> None:
    assert clean_url(url) == expected


@pytest.mark.parametrize(
    "url",
    [
        "https://abola.pt/noticias/a-1/",
        "https://ABOLA.pt/noticias/a-1?ref=x",
        "https://www.abola.pt/noticias/a-1/#topo",
        "https://www.abola.pt/noticias/a-1",
    ],
)
def test_one_article_has_one_clean_address(url: str) -> None:
    assert clean_url(url, SOURCES["abola"].hosts) == "https://www.abola.pt/noticias/a-1"


def test_clean_url_keeps_other_hosts_and_the_first_page() -> None:
    hosts = SOURCES["abola"].hosts
    assert clean_url("https://example.com/a/", hosts) == "https://example.com/a"
    assert clean_url("https://abola.pt/", hosts) == "https://www.abola.pt/"


@pytest.mark.parametrize(
    ("local", "utc_hour"), [("2026-07-01T21:30:00", 20), ("2026-12-01T21:30:00", 21)]
)
def test_time_without_offset_is_lisbon_time(local: str, utc_hour: int) -> None:
    article = Article(
        newspaper="A Bola",
        website="abola",
        url="https://www.abola.pt/noticias/a-1",
        title_raw="  Águia\x00 \n voa ",
        tags=("benfica",),
        published_at=datetime.fromisoformat(local),
        seen_at=SEEN,
    )
    assert article.published_at is not None
    assert (article.published_at.hour, article.published_at.tzinfo) == (utc_hour, UTC)
    assert article.title_raw == "Águia voa"


@pytest.mark.parametrize("premium", [True, None])
def test_text_is_refused_unless_the_article_is_free(premium: bool | None) -> None:
    with pytest.raises(ValueError, match="only a free article"):
        Article(
            newspaper="A Bola",
            website="abola",
            url="https://www.abola.pt/noticias/a-1",
            title_raw="Título",
            tags=("benfica",),
            seen_at=SEEN,
            is_premium=premium,
            content_raw="<p>Texto</p>",
        )


def test_robots_rules() -> None:
    robots = Robots(
        "User-agent: GPTBot\nDisallow: /\n\n"
        "User-agent: Other\nUser-agent: *\nCrawl-delay: 7\n"
        "Disallow: /admin # private\nDisallow: /*?*q=\nDisallow: /*.pdf$\nAllow: /admin/news\n",
        "sports-news-scraper",
    )
    assert robots.crawl_delay == 7
    assert robots.allows("https://a.pt/noticias/x-1")
    assert robots.allows("https://a.pt/admin/news/1")
    assert robots.allows("https://a.pt/x.pdf.html")
    assert not robots.allows("https://a.pt/admin")
    assert not robots.allows("https://a.pt/list?page=2&q=x")
    assert not robots.allows("https://a.pt/x.pdf")


def test_robots_compares_the_same_form_of_a_path() -> None:
    robots = Robots("User-agent: *\nDisallow: /4196/\nDisallow: /notícias\n", "x")
    assert not robots.allows("https://a.pt/%34196/x")
    assert not robots.allows("https://a.pt/not%c3%adcias")


def test_robots_with_many_wildcards_is_fast() -> None:
    robots = Robots("User-agent: *\nDisallow: /" + "*a" * 30 + "b$\n", "x")
    assert robots.allows("https://a.pt/" + "a" * 2000)


def test_robots_rules_for_our_name_win() -> None:
    text = "User-agent: *\nDisallow:\n\nUser-agent: Sports-News-Scraper\nDisallow: /\n"
    assert not Robots(text, "sports-news-scraper").allows("https://a.pt/")


@pytest.mark.parametrize("name", ["sports-news-scraper/0.1", "Sports-News-Scraper / 2"])
def test_robots_ignores_the_version_in_a_name(name: str) -> None:
    text = f"User-agent: *\nDisallow:\n\nUser-agent: {name}\nDisallow: /\n"
    assert not Robots(text, "sports-news-scraper").allows("https://a.pt/")
    assert not Robots(text, "sports-news-scraper/0.1").allows("https://a.pt/")
    assert Robots(text, "sports-news").allows("https://a.pt/")


def test_registry_agrees_with_sources_document() -> None:
    document = Path(__file__).parents[2] / "docs" / "SOURCES.md"
    rows = dict(re.findall(r"^\| ([^|]+?) \| `(\w+)` \|", document.read_text("utf-8"), re.M))
    for source in SOURCES.values():
        assert source.approved == (rows[source.newspaper] == "approved")


@pytest.mark.parametrize(("name", "model"), [("article", Article), ("check", CheckReport)])
def test_contract_matches_the_message(name: str, model: type[BaseModel]) -> None:
    contract = Path(__file__).parents[2] / "contracts" / f"{name}.schema.json"
    assert json.loads(contract.read_text("utf-8")) == model.model_json_schema()


def test_cli_needs_a_club_map(capsys: pytest.CaptureFixture[str], tmp_path: Path) -> None:
    assert main(["check", "abola", "--clubs", str(tmp_path / "none.toml")]) == 2
    assert "can't read" in capsys.readouterr().err
