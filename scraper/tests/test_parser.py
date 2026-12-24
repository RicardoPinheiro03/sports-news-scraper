from datetime import UTC, datetime

import pytest

from sports_news.errors import LayoutError
from sports_news.fetcher import Page
from sports_news.layout import describe_links, describe_text
from sports_news.models import Article
from sports_news.parser import parse_article, parse_club_page
from sports_news.sources import SOURCES
from tests.conftest import fixture

NOW = datetime(2026, 7, 2, tzinfo=UTC)
ALL = pytest.mark.parametrize("name", sorted(SOURCES))


def page(name: str, body: bytes, charset: str | None = "utf-8") -> Page:
    return Page(SOURCES[name].clubs["benfica"], body, charset, {})


def article(name: str, body: bytes, charset: str | None = "utf-8") -> Article:
    return parse_article(SOURCES[name], page(name, body, charset), "https://x", "benfica", NOW)


@ALL
def test_club_page(name: str) -> None:
    found = parse_club_page(SOURCES[name], page(name, fixture(name, "club")))
    assert list(found.values()) == [
        "Benfica vence na estreia inventada",
        "Lesão no treino da Águia",
        "Exclusivo para assinantes",
    ]
    assert all(url.startswith(f"https://www.{name}.pt/") and "utm_" not in url for url in found)


@ALL
@pytest.mark.parametrize("body", [b"<html><body><p>Novo desenho</p></body></html>", b""])
def test_club_page_with_changed_layout(name: str, body: bytes) -> None:
    with pytest.raises(LayoutError):
        parse_club_page(SOURCES[name], page(name, body))


@ALL
def test_free_article(name: str) -> None:
    result = article(name, fixture(name, "article"))
    assert result.title_raw == "Benfica vence na estreia inventada"
    assert result.newspaper == SOURCES[name].newspaper
    assert result.section == "Futebol"
    assert result.tags == ("benfica",)
    assert result.published_at == datetime(2026, 7, 1, 20, 30, tzinfo=UTC)
    assert result.is_premium is False
    assert result.content_raw is not None
    assert "<p>A equipa da Luz começou bem.</p>" in result.content_raw
    assert "<blockquote>Não foi fácil.</blockquote>" in result.content_raw
    assert "Outra notícia" not in result.content_raw
    assert "<img" not in result.content_raw and "<script" not in result.content_raw


@ALL
def test_premium_article_has_no_text(name: str) -> None:
    result = article(name, fixture(name, "premium"))
    assert result.is_premium is True
    assert result.content_raw is None
    assert "reservado" not in result.model_dump_json()


@ALL
def test_article_without_optional_fields(name: str) -> None:
    body = b'<meta property="og:title" content="T"><article>Texto</article>'
    result = article(name, body)
    assert (result.section, result.published_at, result.is_premium) == (None, None, None)
    # The page does not say that it is free, so its text is not kept.
    assert result.content_raw is None


@ALL
def test_article_with_changed_layout(name: str) -> None:
    with pytest.raises(LayoutError, match="no title"):
        article(name, b"<html><body><article>Texto</article></body></html>")
    without_text = fixture(name, "article").replace(b"<section", b"<div")
    with pytest.raises(LayoutError, match="no text"):
        article(name, without_text)


def test_accents_in_an_old_encoding() -> None:
    body = '<meta property="og:title" content="Lesão na Águia">'.encode("iso-8859-1")
    assert article("abola", body, "iso-8859-1").title_raw == "Lesão na Águia"


@ALL
def test_layout_shows_the_structure_but_no_text(name: str) -> None:
    source = SOURCES[name]
    links = "\n".join(describe_links(source, page(name, fixture(name, "club"))))
    assert "links used: main > div > h2 > a" in links
    text = "\n".join(describe_text(source, page(name, fixture(name, "article"))))
    assert "found by the rule: " in text
    assert "Benfica" not in links + text and "Luz" not in links + text
