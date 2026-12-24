import json
from datetime import UTC, datetime

import httpx
import pytest

from sports_news.errors import PublishError
from sports_news.fetcher import Fetcher
from sports_news.publisher import JsonLinesPublisher
from sports_news.scraper import Scraper
from tests.conftest import FakeClock, FakeWebsite, ListPublisher, approved, fixture

LATEST, CLUB, PORTO = "/ultimas-noticias", "/futebol/benfica-450", "/futebol/fc-porto-451"
SITE = "https://www.abola.pt"
FREE, INJURY, PREMIUM = (
    "/noticias/benfica-vence-1001",
    "/noticias/aguia-ferida-1002",
    "/noticias/exclusivo-1003",
)


@pytest.fixture
def publisher() -> ListPublisher:
    return ListPublisher()


@pytest.fixture
def scraper(
    website: FakeWebsite, fetcher: Fetcher, publisher: ListPublisher, clock: FakeClock
) -> Scraper:
    website.pages |= {
        LATEST: httpx.Response(200, content=fixture("abola", "club")),
        CLUB: httpx.Response(200, content=fixture("abola", "club")),
        FREE: httpx.Response(200, content=fixture("abola", "article")),
        INJURY: httpx.Response(200, content=fixture("abola", "article")),
        PREMIUM: httpx.Response(200, content=fixture("abola", "premium")),
    }
    return Scraper(approved("abola"), lambda: {"benfica": SITE + CLUB}, fetcher, publisher, clock)


def test_a_check_without_news_reads_only_the_list(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    report, wait = scraper.check()
    assert (report.found, report.new, report.failed, report.error) == (3, 3, 0, None)
    assert wait == 300
    # The oldest article goes first.
    assert [a.url.rpartition("-")[2] for a in publisher.articles] == ["1003", "1002", "1001"]

    scraper.check()  # After news, the club pages are read once more.
    website.requests.clear()
    report, _ = scraper.check()
    assert (report.found, report.new) == (3, 0)
    assert website.paths() == ["/robots.txt", LATEST]
    assert len(publisher.articles) == 3


def test_reads_an_article_again_when_its_title_changes(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    scraper.check()
    changed = fixture("abola", "club").replace("Lesão no".encode(), b"Susto no")
    website.pages |= {
        LATEST: httpx.Response(200, content=changed),
        CLUB: httpx.Response(200, content=changed),
    }
    report, _ = scraper.check()
    assert report.new == 1
    assert publisher.articles[-1].url.endswith(INJURY)


def test_one_broken_article_does_not_stop_the_others(
    scraper: Scraper, website: FakeWebsite
) -> None:
    website.pages[INJURY] = httpx.Response(404)
    report, _ = scraper.check()
    assert (report.new, report.failed) == (2, 1)
    for _ in range(4):
        scraper.check()
    assert website.paths().count(INJURY) == 3


def test_an_article_that_was_not_delivered_is_sent_later(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    def club_page(request: httpx.Request) -> httpx.Response:
        if "If-None-Match" in request.headers:
            return httpx.Response(304)
        return httpx.Response(200, headers={"ETag": '"1"'}, content=fixture("abola", "club"))

    website.pages |= {LATEST: club_page, CLUB: club_page}
    publisher.error = PublishError("down")
    report, _ = scraper.check()
    assert (report.new, report.error) == (0, "down")

    publisher.error = None
    assert scraper.check()[0].new == 3
    website.requests.clear()
    report, _ = scraper.check()
    assert (report.found, report.new, report.error) == (3, 0, None)
    assert website.paths() == ["/robots.txt", LATEST]


def test_waits_a_day_when_blocked(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages[INJURY] = httpx.Response(403)
    report, wait = scraper.check()
    assert wait == 24 * 3600
    assert report.error is not None
    assert FREE not in website.paths()


def test_slows_down_after_429_and_returns_slowly(scraper: Scraper, website: FakeWebsite) -> None:
    good = website.pages[CLUB]
    website.pages[CLUB] = httpx.Response(429)
    assert [scraper.check()[1] for _ in range(2)] == [600, 1200]
    website.pages[CLUB] = httpx.Response(429, headers={"Retry-After": "9000"})
    assert scraper.check()[1] == 9000
    website.pages[CLUB] = good
    assert [scraper.check()[1] for _ in range(4)] == [1200, 600, 300, 300]


def test_checks_less_often_at_night(scraper: Scraper, clock: FakeClock) -> None:
    clock.start = datetime(2026, 7, 1, 1, tzinfo=UTC)
    assert scraper.check()[1] == 900


def test_empty_club_page_is_an_error(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages[CLUB] = httpx.Response(200, text="<html><body></body></html>")
    report, _ = scraper.check()
    assert report.error is not None and "no articles" in report.error


def test_json_output_keeps_accents(
    scraper: Scraper, publisher: ListPublisher, capsys: pytest.CaptureFixture[str]
) -> None:
    import sys

    scraper.check()
    JsonLinesPublisher(sys.stdout).publish(publisher.articles[-1])
    output = capsys.readouterr().out
    assert output.count("\n") == 1
    assert "começou" in json.loads(output)["content_raw"]


def test_a_short_outage_loses_nothing(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher, clock: FakeClock
) -> None:
    good = website.pages[INJURY]
    website.pages[INJURY] = httpx.Response(503)
    for _ in range(5):
        scraper.check()
    assert website.paths().count(INJURY) == 3 * 4  # After 3 checks, it waits an hour.
    website.pages[INJURY] = good
    clock.passed += 3600
    assert scraper.check()[0].new == 1
    assert publisher.articles[-1].url.endswith(INJURY)


def test_one_blocked_article_does_not_block_the_others_forever(
    scraper: Scraper, website: FakeWebsite
) -> None:
    website.pages[PREMIUM] = httpx.Response(403)
    assert [scraper.check()[0].new for _ in range(4)] == [0, 0, 2, 0]


def test_an_article_that_leads_to_another_page_is_an_error(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    website.pages[INJURY] = httpx.Response(301, headers={"Location": CLUB})
    assert scraper.check()[0].failed == 1
    assert len(publisher.articles) == 2


def test_an_unknown_problem_does_not_stop_the_loop(
    scraper: Scraper,
    website: FakeWebsite,
    publisher: ListPublisher,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    publisher.error = RuntimeError("Segredo")
    report, _ = scraper.check()
    assert (report.failed, report.error) == (3, None)

    monkeypatch.setattr(scraper, "_collect", lambda _: 1 / 0)
    report, wait = scraper.check()
    assert (report.error, wait) == ("unexpected ZeroDivisionError", 300)


def test_checks_less_often_when_the_layout_changed(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages[CLUB] = httpx.Response(200, text="<p>Novo</p>")
    assert [scraper.check()[1] for _ in range(2)] == [600, 1200]


@pytest.mark.parametrize("then", [403, 404])
def test_each_kind_of_failure_has_its_own_count(
    scraper: Scraper,
    website: FakeWebsite,
    publisher: ListPublisher,
    clock: FakeClock,
    then: int,
) -> None:
    good = website.pages[INJURY]
    for status in (503, 503, 503, then):
        website.pages[INJURY] = httpx.Response(status)
        scraper.check()
        clock.passed += 3600
    website.pages[INJURY] = good
    scraper.check()
    assert any(a.url.endswith(INJURY) for a in publisher.articles)


def test_a_bad_validator_is_used_only_once(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages[CLUB] = httpx.Response(
        200, headers=[(b"ETag", b'"\xe9"')], content=fixture("abola", "club")
    )
    errors = [scraper.check()[0].error for _ in range(3)]
    assert errors[0] is None and errors[2] is None
