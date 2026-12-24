from datetime import UTC, datetime

import pytest

from sports_news.errors import BlockedError, LayoutError
from sports_news.fetcher import Page
from sports_news.layout import describe_links, describe_text
from sports_news.models import Article
from sports_news.parser import parse_article, parse_club_page, parse_list
from sports_news.sources import SOURCES
from tests.conftest import fixture

NOW = datetime(2026, 7, 2, tzinfo=UTC)
CLUB_PAGES = {
    "abola": "https://www.abola.pt/futebol/benfica-450",
    "record": "https://www.record.pt/futebol/futebol-nacional/liga-betclic/benfica",
}
ALL = pytest.mark.parametrize("name", sorted(SOURCES))


def page(name: str, body: bytes, charset: str | None = "utf-8") -> Page:
    return Page(CLUB_PAGES[name], body, charset, {})


ARTICLES = {
    "abola": "https://www.abola.pt/noticias/x-1",
    "record": "https://www.record.pt/futebol/benfica/detalhe/x",
}


def article(name: str, body: bytes, charset: str | None = "utf-8") -> Article:
    url = ARTICLES[name]
    return parse_article(SOURCES[name], Page(url, body, charset, {}), url, ["benfica"], NOW)


def with_data(data: str, text: str = "Texto") -> bytes:
    script = f'<script type="application/ld+json">{data}</script>'
    return (
        f'{script}<main><section id="article_body" class="news-content">{text}</section></main>'
    ).encode("utf-8", "surrogatepass")


@ALL
def test_club_page(name: str) -> None:
    found = parse_club_page(SOURCES[name], page(name, fixture(name, "club")), CLUB_PAGES[name])
    assert list(found.values()) == [
        "Benfica vence na estreia inventada",
        "Lesão no treino da Águia",
        "Exclusivo para assinantes",
    ]
    assert all(url.startswith(f"https://www.{name}.pt/") and "utm_" not in url for url in found)


def test_a_derby_is_on_two_club_pages_of_record() -> None:
    folder = "/futebol/futebol-nacional/liga-betclic"
    derby = (
        f'<article class="destaques"><h2><a href="{folder}/benfica/detalhe/x">D</a></h2></article>'
    )
    for club in ("benfica", "fc-porto"):
        url = f"https://www.record.pt{folder}/{club}"
        found = parse_club_page(SOURCES["record"], Page(url, derby.encode(), "utf-8", {}), url)
        assert list(found.values()) == ["D"]


@ALL
@pytest.mark.parametrize("final", ["/futebol", "/", "/futebol/porto-7"])
def test_club_page_that_leads_to_another_page(name: str, final: str) -> None:
    away = Page(f"https://www.{name}.pt{final}", fixture(name, "club"), "utf-8", {})
    with pytest.raises(LayoutError, match="leads to another page"):
        parse_club_page(SOURCES[name], away, CLUB_PAGES[name])


@ALL
def test_club_page_with_another_form_of_its_address(name: str) -> None:
    source, url, body = SOURCES[name], CLUB_PAGES[name], fixture(name, "club")
    short = url.replace("www.", "")
    expected = parse_club_page(source, page(name, body), url)
    for final, in_map in [(short, url), (url + "/", url), (url, short + "/"), (short, short)]:
        assert parse_club_page(source, Page(final, body, "utf-8", {}), in_map) == expected


@pytest.mark.parametrize(
    ("url", "body"),
    [
        ("https://www.abola.pt/captcha", b""),
        ("https://www.abola.pt/x", b"<p>Solve this CAPTCHA</p>"),
    ],
)
def test_club_page_or_article_that_leads_to_a_captcha(url: str, body: bytes) -> None:
    away = Page(url, body, "utf-8", {})
    with pytest.raises(BlockedError):
        parse_club_page(SOURCES["abola"], away, CLUB_PAGES["abola"])
    with pytest.raises(BlockedError):
        parse_article(SOURCES["abola"], away, ARTICLES["abola"], ["benfica"], NOW)


def test_article_that_leads_to_an_empty_page() -> None:
    away = Page("https://www.abola.pt/x", b"", "utf-8", {})
    with pytest.raises(LayoutError):
        parse_article(SOURCES["abola"], away, ARTICLES["abola"], ["benfica"], NOW)


def test_links_with_both_hosts_are_one_article() -> None:
    body = (
        b'<main><a href="https://abola.pt/noticias/a-1/"><img></a>'
        b'<a href="https://www.abola.pt/noticias/a-1">A</a></main>'
    )
    found = parse_list(SOURCES["abola"], page("abola", body))
    assert found == {"https://www.abola.pt/noticias/a-1": "A"}


@ALL
@pytest.mark.parametrize("body", [b"<html><body><p>Novo desenho</p></body></html>", b""])
def test_club_page_with_changed_layout(name: str, body: bytes) -> None:
    with pytest.raises(LayoutError):
        parse_club_page(SOURCES[name], page(name, body), CLUB_PAGES[name])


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
    body = b'<meta property="og:title" content="T">' + with_data('{"@type": "NewsArticle"}')
    result = article(name, body)
    assert (result.section, result.published_at, result.is_premium) == (None, None, None)
    # The page does not say that it is free, so its text is not kept.
    assert result.content_raw is None


@ALL
def test_article_with_changed_layout(name: str) -> None:
    with pytest.raises(LayoutError, match="no title"):
        article(name, with_data('{"@type": "NewsArticle"}'))
    with pytest.raises(LayoutError, match="no article data"):
        article(name, b'<meta property="og:title" content="T"><article>Texto</article>')
    without_text = fixture(name, "article").replace(b"<section", b"<div")
    with pytest.raises(LayoutError, match="no text"):
        article(name, without_text)


def test_accents_in_an_old_encoding() -> None:
    data = '{"@type": "NewsArticle", "headline": "Lesão na Águia"}'
    body = with_data(data).decode().encode("iso-8859-1")
    assert article("abola", body, "iso-8859-1").title_raw == "Lesão na Águia"


@ALL
def test_layout_shows_the_structure_but_no_text(name: str) -> None:
    source = SOURCES[name]
    links = "\n".join(describe_links(source, page(name, fixture(name, "club"))))
    assert "   3 links used: main > " in links
    assert "used links by folder: /" in links
    assert "0 used links with a time in their text" in links
    text = "\n".join(describe_text(source, page(name, fixture(name, "article"))))
    assert "found by the rule: " in text
    assert "Benfica" not in links + text and "Luz" not in links + text


@pytest.mark.parametrize(
    ("data", "premium"),
    [
        ('{"@type": "NewsArticle", "isAccessibleForFree": true}', False),
        ('{"@type": "NewsArticle", "isAccessibleForFree": 1}', None),
        ('{"@type": "NewsArticle", "isAccessibleForFree": ["true"]}', None),
        (
            '{"@type": "NewsArticle", "isAccessibleForFree": true,'
            ' "hasPart": {"isAccessibleForFree": "False"}}',
            True,
        ),
        (
            '[{"@type": "NewsArticle", "isAccessibleForFree": true},'
            ' {"@type": "WebPage", "isAccessibleForFree": false}]',
            True,
        ),
    ],
)
def test_text_is_kept_only_when_nothing_says_premium(data: str, premium: bool | None) -> None:
    result = article("abola", b'<meta property="og:title" content="T">' + with_data(data))
    assert result.is_premium is premium
    assert (result.content_raw is not None) == (premium is False)


FREE_ARTICLE = '"@type": "NewsArticle", "isAccessibleForFree": true'


@pytest.mark.parametrize(
    "value",
    [
        "false",
        '"False"',
        '" FALSE "',
        '"https://schema.org/False"',
        '"http://schema.org/False"',
        '"http://www.schema.org/False"',
        '"schema:False"',
        "0",
        "0.0",
    ],
)
def test_each_form_of_false_is_premium(value: str) -> None:
    closed = f'{{"@type": "NewsArticle", "isAccessibleForFree": {value}}}'
    for data in (
        closed,
        f'{{{FREE_ARTICLE}, "hasPart": {{"isAccessibleForFree": {value}}}}}',
        f'{{{FREE_ARTICLE}, "hasPart": [{{"hasPart": [{{"isAccessibleForFree": {value}}}]}}]}}',
        f'[{{{FREE_ARTICLE}}}, {{"@type": "WebPage", "mainEntity": {closed}}}]',
        f'{{"@graph": [{{{FREE_ARTICLE}}}, {{"@type": "WebPage", "mainEntity": [{closed}]}}]}}',
    ):
        result = article("abola", b'<meta property="og:title" content="T">' + with_data(data))
        assert (result.is_premium, result.content_raw) == (True, None), data


@pytest.mark.parametrize(
    "value", ["true", '"True"', '"https://schema.org/True"', '"http://schema.org/True"']
)
def test_each_form_of_true_is_free(value: str) -> None:
    data = f'{{"@type": "NewsArticle", "headline": "T", "isAccessibleForFree": {value}}}'
    result = article("abola", with_data(data))
    assert result.is_premium is False
    assert result.content_raw is not None


@pytest.mark.parametrize("value", ["null", '""', '"no"', "2", "[]", '{"@value": false}'])
def test_an_unknown_value_means_no_text(value: str) -> None:
    for data in (
        f'{{"@type": "NewsArticle", "isAccessibleForFree": {value}}}',
        f'{{{FREE_ARTICLE}, "hasPart": {{"isAccessibleForFree": {value}}}}}',
    ):
        result = article("abola", b'<meta property="og:title" content="T">' + with_data(data))
        assert (result.is_premium, result.content_raw) == (None, None), data


@pytest.mark.parametrize(
    "extra",
    [
        f'"headline": "{"Segredo " * 200}"',
        '"headline": "T", "datePublished": "Segredo"',
        '"headline": "T", "datePublished": "0001-01-01T00:00:00+01:00"',
    ],
)
def test_errors_show_no_text_of_the_page(extra: str) -> None:
    with pytest.raises(LayoutError) as caught:
        article("abola", with_data(f'{{"@type": "NewsArticle", {extra}}}'))
    assert "Segredo" not in str(caught.value)


def test_strange_input_does_not_break_the_parser() -> None:
    deep = "[" * 100_000
    body = with_data(deep) + with_data('{"@type": "NewsArticle", "headline": "Golo \\ud83d"}')
    assert article("abola", body).title_raw == "Golo"
    link = b'<main><a href="/noticias/a-1">A</a><a href="/noticias/&#1;-2">B</a></main>'
    club = page("abola", link + b'<a href="https://[bad">C</a>')
    assert list(parse_club_page(SOURCES["abola"], club, CLUB_PAGES["abola"]).values()) == ["A"]
    assert list(describe_links(SOURCES["abola"], club))


def test_page_with_a_captcha_is_a_block() -> None:
    with pytest.raises(BlockedError):
        parse_club_page(
            SOURCES["abola"], page("abola", b"<p>Solve this CAPTCHA</p>"), CLUB_PAGES["abola"]
        )
    away = Page("https://www.abola.pt/captcha", b"", "utf-8", {})
    with pytest.raises(BlockedError):
        parse_article(SOURCES["abola"], away, ARTICLES["abola"], ["benfica"], NOW)


@ALL
def test_a_captcha_on_the_address_of_an_article_is_a_block(name: str) -> None:
    with pytest.raises(BlockedError):
        article(name, b"<title>Um momento</title><p>Solve this CAPTCHA</p>")


@ALL
def test_an_article_can_mention_a_captcha(name: str) -> None:
    body = fixture(name, "article").replace(b"A equipa da Luz", b"O CAPTCHA da Luz")
    result = article(name, body)
    assert result.content_raw is not None and "CAPTCHA" in result.content_raw


def test_a_captcha_script_for_a_form_is_not_a_block() -> None:
    script = b'<p>Texto</p><script src="/recaptcha/api.js">captcha()</script>'
    with pytest.raises(LayoutError):
        parse_club_page(SOURCES["abola"], page("abola", script), CLUB_PAGES["abola"])
    with pytest.raises(LayoutError):
        article("abola", script)


def test_a_long_page_with_a_captcha_note_is_a_changed_layout() -> None:
    note = b"<p>" + b"palavra " * 200 + b"</p><footer>Protegido por reCAPTCHA</footer>"
    with pytest.raises(LayoutError):
        parse_club_page(SOURCES["abola"], page("abola", note), CLUB_PAGES["abola"])
    tennis = Page("https://www.abola.pt/noticias/challenger-porto", b"<p>a</p>", "utf-8", {})
    with pytest.raises(LayoutError):
        parse_article(SOURCES["abola"], tennis, ARTICLES["abola"], ["benfica"], NOW)


def test_an_unreadable_part_of_the_data_means_no_text() -> None:
    free = b'{"@type": "NewsArticle", "headline": "A", "isAccessibleForFree": true}'
    broken = b'<script type="application/ld+json">{"isAccessibleForFree": false,}</script>'
    result = article("abola", with_data(free.decode()) + broken)
    assert (result.is_premium, result.content_raw) == (None, None)


def test_an_empty_part_of_the_data_does_not_matter() -> None:
    free = '{"@type": "NewsArticle", "headline": "A", "isAccessibleForFree": true}'
    empty = b'<script type="application/ld+json"> </script>'
    assert article("abola", with_data(free) + empty).content_raw is not None


def test_layout_counts_links_with_a_time() -> None:
    body = '<main><a href="/noticias/a-1">Golo há 5 min</a></main>'.encode()
    assert "   1 used links with a time in their text" in describe_links(
        SOURCES["abola"], page("abola", body)
    )


def test_layout_stays_on_one_line() -> None:
    body = b'<main><div id="x\n::error::y"><a href="/noticias/a-1">A</a></div></main>'
    lines = list(describe_links(SOURCES["abola"], page("abola", body)))
    assert not any("\n" in line for line in lines)
