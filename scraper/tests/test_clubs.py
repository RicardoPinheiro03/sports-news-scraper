"""The club map file, and one check of several clubs."""

from collections.abc import Callable
from pathlib import Path

import httpx
import pytest

from sports_news.clubs import ClubMap
from sports_news.errors import ClubMapError
from sports_news.fetcher import Fetcher
from sports_news.scraper import Scraper
from sports_news.sources import SOURCES
from tests.conftest import CLUB_MAP, FakeClock, FakeWebsite, ListPublisher, approved, fixture

LATEST = "/ultimas-noticias"
CLUBS = {name: f"https://www.abola.pt/futebol/{name}-1" for name in ("benfica", "braga", "porto")}
PAGES = {name: f"/futebol/{name}-1" for name in CLUBS}
Setup = Callable[..., Scraper]


def links(*names: str) -> httpx.Response:
    items = "".join(f'<h2><a href="/noticias/{name}">Notícia {name}</a></h2>' for name in names)
    return httpx.Response(200, html=f"<main>{items}</main>")


@pytest.fixture
def clubs() -> dict[str, str]:
    return dict(CLUBS)


@pytest.fixture
def publisher() -> ListPublisher:
    return ListPublisher()


@pytest.fixture
def scraper(
    website: FakeWebsite,
    fetcher: Fetcher,
    publisher: ListPublisher,
    clock: FakeClock,
    clubs: dict[str, str],
) -> Scraper:
    article = httpx.Response(200, content=fixture("abola", "article"))
    website.pages |= {
        LATEST: links("derby-3", "b-2"),
        PAGES["benfica"]: links("derby-3", "b-2", "b-1"),
        PAGES["braga"]: links("g-1"),
        PAGES["porto"]: links("derby-3", "p-1"),
        **{f"/noticias/{n}": article for n in ("derby-3", "b-2", "b-1", "g-1", "p-1", "new-4")},
    }
    return Scraper(approved("abola"), lambda: clubs, fetcher, publisher, clock)


def published(publisher: ListPublisher) -> list[tuple[str, tuple[str, ...]]]:
    return [(a.url.rpartition("/")[2], a.tags) for a in publisher.articles]


def test_first_check_reads_every_club_and_joins_a_derby(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    report, _ = scraper.check()
    assert (report.found, report.new, report.error) == (5, 5, None)
    # The clubs take turns, and the oldest article of each club is first.
    assert published(publisher) == [
        ("b-1", ("benfica",)),
        ("g-1", ("braga",)),
        ("p-1", ("porto",)),
        ("b-2", ("benfica",)),
        ("derby-3", ("benfica", "porto")),
    ]
    assert website.paths().count("/noticias/derby-3") == 1
    assert all(b - a >= 5 for a, b in zip(website.times, website.times[1:], strict=False))


def test_club_pages_are_read_only_when_there_is_news(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    scraper.check()
    website.requests.clear()
    scraper.check()  # Once more, because a club page can be slower than the latest news.
    assert website.paths() == ["/robots.txt", LATEST, *PAGES.values()]
    website.requests.clear()
    scraper.check()
    assert website.paths() == ["/robots.txt", LATEST]

    website.pages |= {
        LATEST: links("new-4", "derby-3"),
        PAGES["braga"]: links("new-4", "g-1"),
    }
    website.requests.clear()
    assert scraper.check()[0].new == 1
    assert website.paths() == ["/robots.txt", LATEST, *PAGES.values(), "/noticias/new-4"]
    assert published(publisher)[-1] == ("new-4", ("braga",))


def test_an_article_that_appears_on_a_second_club_page_is_sent_again(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    scraper.check()
    website.pages |= {LATEST: links("new-4"), PAGES["braga"]: links("b-2", "g-1")}
    assert scraper.check()[0].new == 1
    assert published(publisher)[-1] == ("b-2", ("benfica", "braga"))


def test_an_article_that_leaves_one_club_page_is_not_sent_again(
    scraper: Scraper, website: FakeWebsite
) -> None:
    scraper.check()
    website.pages |= {LATEST: links("new-4"), PAGES["porto"]: links("p-1")}
    assert scraper.check()[0].new == 0


def test_one_wrong_club_page_does_not_stop_the_others(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    website.pages[PAGES["braga"]] = httpx.Response(404)
    report, wait = scraper.check()
    assert report.new == 4
    assert report.error is not None and report.error.startswith("braga: ")
    assert wait == 300
    scraper.check()

    # Only this page is tried again.
    website.pages[PAGES["braga"]] = links("g-1")
    website.requests.clear()
    report, _ = scraper.check()
    assert (report.new, report.error) == (1, None)
    assert website.paths() == ["/robots.txt", LATEST, PAGES["braga"], "/noticias/g-1"]


def test_a_block_stops_the_check_and_loses_no_club(scraper: Scraper, website: FakeWebsite) -> None:
    good = website.pages[PAGES["braga"]]
    website.pages[PAGES["braga"]] = httpx.Response(403)
    assert scraper.check()[1] == 24 * 3600
    assert PAGES["porto"] not in website.paths()
    website.pages[PAGES["braga"]] = good
    assert scraper.check()[0].new == 5


def test_a_changed_latest_page_does_not_hide_news(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages[LATEST] = httpx.Response(200, html="<p>Novo</p>")
    report, wait = scraper.check()
    assert report.new == 5
    assert report.error is not None and "no articles" in report.error
    assert wait == 600


def test_a_new_club_is_read_at_the_next_check(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str]
) -> None:
    del clubs["porto"]
    assert scraper.check()[0].new == 4
    scraper.check()
    clubs["porto"] = CLUBS["porto"]
    website.requests.clear()
    # The derby is sent again, now with two tags.
    assert scraper.check()[0].new == 2
    assert website.paths().count(PAGES["benfica"]) == 0


def test_a_mistake_in_the_file_does_not_stop_a_running_scraper(
    website: FakeWebsite, fetcher: Fetcher, clock: FakeClock, tmp_path: Path, scraper: Scraper
) -> None:
    file = tmp_path / "clubs.toml"
    club_map = ClubMap(file, SOURCES["abola"])
    running = Scraper(approved("abola"), club_map.read, fetcher, ListPublisher(), clock)
    assert "can't read" in (running.check()[0].error or "")
    file.write_text(f'[abola]\nbenfica = "{CLUBS["benfica"]}"\n', "utf-8")
    assert running.check()[0].new == 3
    file.write_text("[abola\n", "utf-8")
    website.pages |= {LATEST: links("new-4"), PAGES["benfica"]: links("new-4")}
    report, _ = running.check()
    assert report.new == 1
    assert report.error is not None and "mistake" in report.error


def test_list_pages_counts_articles_and_reads_none(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages[PAGES["braga"]] = httpx.Response(200, html="<p>Novo</p>")
    result = dict(scraper.list_pages())
    assert (result["latest news"], result["benfica"], result["porto"]) == (2, 3, 2)
    assert "no articles" in str(result["braga"])
    assert website.paths() == ["/robots.txt", LATEST, *PAGES.values()]


def test_the_club_map_has_the_18_clubs_of_the_league_on_each_website() -> None:
    maps = [ClubMap(CLUB_MAP, source).read() for source in SOURCES.values()]
    for clubs in maps:
        assert len(clubs) == len(set(clubs.values())) == 18
        assert set(clubs) == set(maps[0])


@pytest.mark.parametrize(
    ("text", "message"),
    [
        ("", "no clubs"),
        ("[abola]\n", "no clubs"),
        ("abola = 1\n", "no clubs"),
        ("[abola\n", "mistake"),
        ('[abola]\n"Vitória SC" = "https://www.abola.pt/futebol/x-1"\n', "small letters"),
        ('[abola]\nporto = "http://www.abola.pt/futebol/x-1"\n', "https address"),
        ('[abola]\nporto = "https://example.com/futebol/x-1"\n', "https address"),
        ('[abola]\nporto = "https://[bad"\n', "https address"),
        ("[abola]\nporto = 3\n", "https address"),
        ('[abola]\nporto = "https://www.abola.pt/"\n', "its own page"),
    ],
)
def test_mistakes_in_the_club_map(tmp_path: Path, text: str, message: str) -> None:
    file = tmp_path / "clubs.toml"
    file.write_text(text, "utf-8")
    with pytest.raises(ClubMapError, match=message):
        ClubMap(file, SOURCES["abola"]).read()
