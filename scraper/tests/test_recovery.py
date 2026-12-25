"""No news is lost, and the website is not overloaded, when something goes wrong."""

from collections import Counter
from collections.abc import Callable
from datetime import UTC, datetime

import httpx
import pytest

from sports_news.errors import ClubMapError, RobotsError, TemporaryError
from sports_news.fetcher import Fetcher, Page
from sports_news.scraper import Scraper
from tests.conftest import FakeClock, FakeWebsite, ListPublisher, approved, fixture

LATEST = "/ultimas-noticias"
SITE = "https://www.abola.pt"
BENFICA, BRAGA, PORTO = (f"/futebol/{name}-1" for name in ("benfica", "braga", "porto"))
HOUR, DAY = 3600.0, 24 * 3600.0
BROKEN = httpx.Response(200, html="<p>Novo</p>")


def links(*names: str, title: str = "Notícia") -> httpx.Response:
    items = "".join(f'<h2><a href="/noticias/{name}">{title} {name}</a></h2>' for name in names)
    return httpx.Response(200, html=f"<main>{items}</main>")


@pytest.fixture
def clubs() -> dict[str, str]:
    return {"benfica": SITE + BENFICA, "braga": SITE + BRAGA, "porto": SITE + PORTO}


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
        LATEST: links("b-1"),
        BENFICA: links("b-1"),
        BRAGA: links("g-1"),
        PORTO: links("p-1"),
        **{f"/noticias/{name}": article for name in ("b-1", "b-2", "b-3", "g-1", "p-1", "p-2")},
    }
    return Scraper(approved("abola"), lambda: clubs, fetcher, publisher, clock)


def sent(publisher: ListPublisher) -> list[tuple[str, tuple[str, ...]]]:
    return [(a.url.rpartition("/")[2], a.tags) for a in publisher.articles]


# An outage


def test_an_outage_stops_the_check_and_loses_nothing(
    scraper: Scraper, website: FakeWebsite
) -> None:
    good = dict(website.pages)
    names = [f"b-{number}" for number in range(1, 100)]
    website.pages[BENFICA] = links(*names)
    website.pages |= {f"/noticias/{name}": httpx.Response(503) for name in names}
    website.pages |= {"/noticias/g-1": httpx.Response(503)}
    report, wait = scraper.check()
    assert (report.new, report.failed, wait) == (0, 2, 600)
    assert report.error is not None and "503" in report.error
    assert len(website.requests) == 5 + 2 * 4

    website.pages |= {f"/noticias/{name}": good["/noticias/b-1"] for name in (*names, "g-1")}
    assert scraper.check()[0].new == 101


def test_club_pages_and_articles_count_together(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages |= {PORTO: httpx.Response(503), "/noticias/b-1": httpx.Response(503)}
    report, wait = scraper.check()
    assert (report.new, report.failed, wait) == (0, 1, 600)
    assert "/noticias/g-1" not in website.paths()


def test_a_good_answer_between_two_problems_does_not_stop_the_check(
    scraper: Scraper, website: FakeWebsite
) -> None:
    website.pages |= {BENFICA: httpx.Response(503), PORTO: httpx.Response(503)}
    report, wait = scraper.check()
    assert (report.new, wait) == (1, 300)


def test_two_club_pages_with_an_outage_do_not_stop_the_others_forever(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    website.pages |= {BENFICA: httpx.Response(503), BRAGA: httpx.Response(503)}
    reports = [scraper.check()[0] for _ in range(4)]
    assert [report.new for report in reports] == [0, 0, 0, 1]
    assert "benfica: skipped for" in (reports[-1].error or "")


@pytest.mark.parametrize("bad", [LATEST, BRAGA, "/noticias/g-1"])
def test_unreadable_robots_txt_is_a_problem_of_the_whole_website(
    scraper: Scraper,
    fetcher: Fetcher,
    publisher: ListPublisher,
    monkeypatch: pytest.MonkeyPatch,
    bad: str,
) -> None:
    get = fetcher.get
    asked: list[str] = []

    def stub(url: str, *rest: object) -> Page | None:
        asked.append(url.removeprefix(SITE))
        if asked[-1] == bad:
            raise RobotsError("can't read robots.txt")
        return get(url)

    with monkeypatch.context() as patch:
        patch.setattr(fetcher, "get", stub)
        report, wait = scraper.check()
    assert (report.error, wait) == ("can't read robots.txt", 300)
    assert asked[-1] == bad  # Nothing is read after it.
    assert scraper.check()[0].error is None
    assert len(publisher.articles) == 3


# Broken pages


def test_a_broken_article_is_tried_again_after_a_day(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher, clock: FakeClock
) -> None:
    good = website.pages["/noticias/g-1"]
    website.pages["/noticias/g-1"] = BROKEN
    first = scraper.check()[0]
    assert first.error == f"1 articles with an unknown layout, first {SITE}/noticias/g-1"
    for _ in range(5):
        scraper.check()
    assert website.paths().count("/noticias/g-1") == 3
    website.pages["/noticias/g-1"] = good
    clock.passed += DAY
    assert scraper.check()[0].new == 1
    assert sent(publisher)[-1] == ("g-1", ("braga",))


def test_slows_down_only_when_all_articles_are_broken(
    scraper: Scraper, website: FakeWebsite
) -> None:
    good = website.pages["/noticias/b-1"]
    website.pages |= {f"/noticias/{name}": BROKEN for name in ("b-1", "g-1", "p-1")}
    report, wait = scraper.check()
    assert (report.failed, wait) == (3, 600)
    assert report.error is not None and report.error.startswith("3 articles")
    website.pages["/noticias/b-1"] = good
    assert scraper.check()[1] == 300


def test_one_broken_article_does_not_slow_down_the_website(
    scraper: Scraper, website: FakeWebsite
) -> None:
    scraper.check()
    website.pages |= {LATEST: links("b-2"), BENFICA: links("b-2"), "/noticias/b-2": BROKEN}
    report, wait = scraper.check()
    assert (report.new, report.failed, wait) == (0, 1, 300)


@pytest.mark.parametrize("answer", [httpx.Response(404), BROKEN])
def test_a_broken_club_page_is_tried_three_times_a_day(
    scraper: Scraper, website: FakeWebsite, answer: httpx.Response
) -> None:
    website.pages[BRAGA] = answer
    reports = [scraper.check()[0] for _ in range(20)]
    assert website.paths().count(BRAGA) == 3
    assert reports[-1].error is not None and "braga: skipped" in reports[-1].error


@pytest.mark.parametrize("answer", [httpx.Response(404), BROKEN])
def test_a_problem_on_the_whole_website_does_not_skip_its_clubs(
    scraper: Scraper, website: FakeWebsite, answer: httpx.Response
) -> None:
    good = dict(website.pages)
    website.pages |= {page: answer for page in (LATEST, BENFICA, BRAGA, PORTO)}
    for _ in range(6):
        assert scraper.check()[0].new == 0
    website.pages |= good
    assert scraper.check()[0].new == 3


@pytest.mark.parametrize("answer", [httpx.Response(404), BROKEN])
def test_clubs_do_not_wait_a_day_when_most_of_them_fail(
    scraper: Scraper, website: FakeWebsite, answer: httpx.Response
) -> None:
    good = dict(website.pages)
    website.pages |= {BENFICA: answer, PORTO: answer}  # Braga still works.
    waits = [scraper.check()[1] for _ in range(6)]
    assert waits == [600, 1200, 2400, 3600, 3600, 3600]
    website.pages |= good
    report, _ = scraper.check()
    assert (report.new, report.error) == (2, None)


def test_clubs_do_not_wait_a_day_when_the_problem_starts_during_a_check(
    scraper: Scraper,
    website: FakeWebsite,
    clubs: dict[str, str],
) -> None:
    clubs |= {name: f"{SITE}/futebol/{name}-1" for name in ("nacional", "rio-ave")}
    website.pages |= {f"/futebol/{name}-1": links("b-1") for name in ("nacional", "rio-ave")}
    good = dict(website.pages)
    scraper.check()

    def last_good_page(_: httpx.Request) -> httpx.Response:
        website.pages |= {path: BROKEN for path in good if path.startswith("/futebol/")}
        return links("p-1")

    # The website breaks in the second reading. Then only the last two clubs are left to read.
    website.pages[PORTO] = last_good_page
    for _ in range(6):
        scraper.check()
    website.pages |= good
    report, _ = scraper.check()
    assert report.error is None


def test_a_broken_club_counts_when_another_one_stops_the_check(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str]
) -> None:
    stop, *_ = add_clubs(website, clubs, 1)
    website.pages |= {PORTO: httpx.Response(404), stop: httpx.Response(429)}
    for _ in range(12):
        # There is news each time, so Benfica and Braga are read, and work.
        website.pages |= {LATEST: links(f"b-{len(website.requests)}")}
        scraper.check()
    assert website.paths().count(PORTO) == 3


def add_clubs(website: FakeWebsite, clubs: dict[str, str], count: int) -> list[str]:
    paths = [f"/futebol/club{number}-1" for number in range(count)]
    clubs |= {path: SITE + path for path in paths}
    website.pages |= {path: links("b-1") for path in paths}
    return paths


def test_two_broken_clubs_do_not_slow_down_the_others_without_news(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str]
) -> None:
    first, second, *_ = add_clubs(website, clubs, 5)
    website.pages |= {first: httpx.Response(404), second: BROKEN}
    assert [scraper.check()[1] for _ in range(8)] == [300] * 8
    assert (website.paths().count(first), website.paths().count(second)) == (3, 3)


@pytest.mark.parametrize(("broken", "requests"), [(2, 3), (3, 6)])
def test_clubs_wait_a_day_unless_more_than_half_fail(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str], broken: int, requests: int
) -> None:
    add_clubs(website, clubs, 1)  # Four clubs together.
    website.pages |= dict.fromkeys((BENFICA, BRAGA, PORTO)[:broken], httpx.Response(404))
    for _ in range(6):
        scraper.check()
    assert website.paths().count(BENFICA) == requests


def test_clubs_without_an_answer_count_as_failed_too(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str]
) -> None:
    add_clubs(website, clubs, 2)  # Five clubs together. Two are broken, and one does not answer.
    website.pages |= {
        BENFICA: httpx.Response(404),
        BRAGA: httpx.Response(503),
        PORTO: httpx.Response(404),
    }
    # Braga waits an hour after three tries. In that time it still counts as failed.
    assert [scraper.check()[1] for _ in range(9)] == [600, 1200, 2400, *[3600] * 6]
    website.pages |= {BENFICA: links("b-1"), PORTO: links("p-1")}
    before = website.paths().count(BENFICA)
    scraper.check()
    assert website.paths().count(BENFICA) == before + 1


@pytest.mark.parametrize("works", [True, False])
def test_an_outage_that_stops_the_check_does_not_make_clubs_wait_a_day(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str], works: bool
) -> None:
    # Benfica is read first. The check stops in the middle, so most clubs are never read.
    *broken, stop = add_clubs(website, clubs, 3)
    clubs |= {f"more{number}": f"{SITE}/futebol/more{number}-1" for number in range(10)}
    website.pages |= {f"/futebol/more{number}-1": links("b-1") for number in range(10)}
    good = dict(website.pages)
    website.pages |= dict.fromkeys((BRAGA, PORTO, *broken), BROKEN)
    website.pages[stop] = httpx.Response(429)
    if not works:
        website.pages[BENFICA] = BROKEN
    for _ in range(5):
        scraper.check()
    website.pages |= good
    assert scraper.check()[0].error is None


@pytest.mark.parametrize("status", [429, 503])
def test_the_page_that_stops_the_check_counts_as_failed(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str], status: int
) -> None:
    # Two clubs work. Then one or two are broken, and the last ones stop the check.
    add_clubs(website, clubs, 2)
    good = dict(website.pages)
    website.pages |= {PORTO: BROKEN, "/futebol/club0-1": BROKEN}
    website.pages["/futebol/club1-1"] = httpx.Response(status)
    if status == 503:
        website.pages["/futebol/club0-1"] = httpx.Response(status)
    for _ in range(5):
        # There is news each time, so all clubs are read.
        website.pages[LATEST] = links(f"b-{len(website.requests)}")
        scraper.check()
    before = website.paths().count(PORTO)
    website.pages |= good
    scraper.check()
    assert website.paths().count(PORTO) == before + 1


def test_more_clubs_are_read_until_as_many_work_as_fail(
    scraper: Scraper, website: FakeWebsite, clubs: dict[str, str]
) -> None:
    *_, first, second = add_clubs(website, clubs, 4)
    scraper.check()
    # In the second reading, the last two break. Then all break, except Benfica.
    website.pages |= {first: BROKEN, second: BROKEN}
    scraper.check()
    website.pages |= {path: BROKEN for path in website.pages if path.startswith("/futebol/")}
    website.pages[BENFICA] = links("b-1")
    for _ in range(4):
        report, wait = scraper.check()
        assert report.error is not None and "skipped" not in report.error
    assert wait == 3600


def test_extra_reads_do_not_hold_back_a_waiting_article(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    article = website.pages["/noticias/g-1"]
    website.pages["/noticias/g-1"] = httpx.Response(503)
    scraper.check()
    website.pages[PORTO] = BROKEN
    scraper.check()
    # Only Porto still has to be read. The extra reads show that all clubs are broken now.
    website.pages |= dict.fromkeys((BENFICA, BRAGA), BROKEN)
    website.pages["/noticias/g-1"] = article
    report, wait = scraper.check()
    assert ("g-1", ("braga",)) in sent(publisher)
    assert report.error is not None and wait == 600


@pytest.mark.parametrize("answer", [httpx.Response(404), BROKEN])
def test_new_articles_do_not_wait_a_day_when_the_whole_website_breaks(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher, answer: httpx.Response
) -> None:
    good = dict(website.pages)
    articles = [path for path in good if path.startswith("/noticias/")]
    website.pages |= dict.fromkeys(articles, answer)
    scraper.check()
    website.pages |= dict.fromkeys(good, answer)
    for _ in range(5):
        scraper.check()
    website.pages |= good
    scraper.check()
    assert {name for name, _ in sent(publisher)} == {"b-1", "g-1", "p-1"}


@pytest.mark.parametrize("silent", [(BENFICA, BRAGA), (BRAGA, PORTO)])
def test_clubs_that_never_answer_do_not_stop_the_news_of_the_others(
    scraper: Scraper,
    website: FakeWebsite,
    publisher: ListPublisher,
    clock: FakeClock,
    clubs: dict[str, str],
    silent: tuple[str, str],
) -> None:
    good, *_ = add_clubs(website, clubs, 3)
    website.pages |= dict.fromkeys(silent, httpx.Response(503))
    for number in range(8):
        name = f"n-{number}"
        website.pages |= {
            LATEST: links(name),
            good: links(name),
            f"/noticias/{name}": website.pages["/noticias/b-2"],
        }
        scraper.check()
        clock.sleep(HOUR)  # The checks are slow, so the wait of a silent club is always over.
        # The first three checks stop, because it can be a problem of the whole website.
        assert (name in {article for article, _ in sent(publisher)}) == (number >= 3)


def test_articles_that_never_answer_do_not_stop_the_others(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher, clock: FakeClock
) -> None:
    dead = ("dead-1", "dead-2")
    website.pages |= {f"/noticias/{name}": httpx.Response(503) for name in dead}
    # The oldest article is the last one in the list, and it is read first.
    website.pages |= dict.fromkeys((BENFICA, BRAGA, PORTO), links("b-2", *dead))
    for _ in range(3):
        scraper.check()
        clock.sleep(HOUR)
    assert not publisher.articles
    scraper.check()
    assert [name for name, _ in sent(publisher)] == ["b-2"]


def test_two_new_problems_still_stop_the_check(scraper: Scraper, website: FakeWebsite) -> None:
    website.pages[BENFICA] = httpx.Response(503)
    for _ in range(3):
        scraper.check()
    website.pages |= {
        LATEST: links("new"),
        BRAGA: httpx.Response(503),
        PORTO: httpx.Response(503),
    }
    before = len(website.requests)
    report, wait = scraper.check()
    assert report.error is not None and wait == 600
    assert not any(path.startswith("/noticias/") for path in website.paths()[before:])


def test_counting_the_pages_stops_when_the_website_is_down(
    scraper: Scraper, website: FakeWebsite
) -> None:
    website.pages |= {page: httpx.Response(503) for page in (LATEST, BENFICA, BRAGA, PORTO)}
    with pytest.raises(TemporaryError):
        list(scraper.list_pages())
    assert BRAGA not in website.paths()


@pytest.mark.parametrize("answer", [httpx.Response(404), BROKEN])
def test_news_arrives_without_the_page_with_the_latest_news(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher, answer: httpx.Response
) -> None:
    website.pages[LATEST] = answer
    report, wait = scraper.check()
    assert (report.new, wait) == (3, 600)
    assert report.error is not None and report.error.startswith("latest news: ")
    for _ in range(3):
        scraper.check()
    website.pages[PORTO] = links("p-2", "p-1")
    assert scraper.check()[0].new == 1


@pytest.mark.parametrize(("status", "wait"), [(403, DAY), (429, 600), (503, 600)])
def test_other_problems_of_the_latest_news_stop_the_check(
    scraper: Scraper, website: FakeWebsite, status: int, wait: float
) -> None:
    website.pages[LATEST] = httpx.Response(status)
    assert scraper.check()[1] == wait
    assert set(website.paths()) == {"/robots.txt", LATEST}


def test_a_club_page_that_is_always_blocked_is_skipped_for_a_week(
    scraper: Scraper, website: FakeWebsite, clock: FakeClock
) -> None:
    website.pages[BRAGA] = httpx.Response(403)
    for _ in range(2):
        report, wait = scraper.check()
        assert (report.new, wait) == (0, DAY)
        clock.sleep(wait)
    assert "braga: skipped for 168.0 hours" in (report.error or "")
    report, wait = scraper.check()
    assert (report.new, wait) == (2, 300)
    assert "braga: skipped for 144.0 hours" in (report.error or "")
    clock.passed += 6 * DAY
    website.pages[BRAGA] = links("g-1")
    report, _ = scraper.check()
    assert (report.new, report.error) == (1, None)


# The lists


def test_a_club_page_that_is_slower_than_the_latest_news(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    for _ in range(2):
        scraper.check()
    website.pages[LATEST] = links("b-2", "b-1")
    assert scraper.check()[0].new == 0
    website.pages[BENFICA] = links("b-2", "b-1")
    assert scraper.check()[0].new == 1
    website.requests.clear()
    scraper.check()
    assert website.paths() == ["/robots.txt", LATEST]


def test_two_saved_versions_of_the_lists_are_not_news(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher
) -> None:
    versions = [links("b-1"), links("b-1", title="Novo título")]
    for number in range(4):
        website.pages |= {LATEST: versions[number % 2], BENFICA: versions[number % 2]}
        scraper.check()
    assert len(publisher.articles) == 4  # Three articles, and one new title.
    website.requests.clear()
    for number in range(10):
        website.pages |= {LATEST: versions[number % 2], BENFICA: versions[number % 2]}
        scraper.check()
    assert set(website.paths()) == {"/robots.txt", LATEST}


def test_an_article_that_leaves_and_returns_is_sent_once(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher, clock: FakeClock
) -> None:
    scraper.check()
    website.pages |= {LATEST: links("p-2"), PORTO: links("p-2")}
    assert scraper.check()[0].new == 1
    clock.passed += 23 * HOUR
    website.pages |= {LATEST: links("b-3"), PORTO: links("p-2", "p-1")}
    assert scraper.check()[0].new == 0


def test_a_renamed_club_loses_its_old_tag(
    scraper: Scraper, publisher: ListPublisher, clubs: dict[str, str]
) -> None:
    scraper.check()
    clubs["fc-porto"] = clubs.pop("porto")
    assert scraper.check()[0].new == 1
    assert sent(publisher)[-1] == ("p-1", ("fc-porto",))


def test_a_removed_club_loses_its_tag(
    scraper: Scraper, website: FakeWebsite, publisher: ListPublisher, clubs: dict[str, str]
) -> None:
    website.pages[PORTO] = links("b-1")
    scraper.check()
    assert ("b-1", ("benfica", "porto")) in sent(publisher)
    del clubs["porto"]
    assert scraper.check()[0].new == 0
    website.pages |= {LATEST: links("b-2"), BRAGA: links("b-1")}
    assert scraper.check()[0].new == 1
    assert sent(publisher)[-1] == ("b-1", ("benfica", "braga"))


def test_an_error_of_the_club_map_stays_in_the_report(
    website: FakeWebsite, fetcher: Fetcher, clock: FakeClock, clubs: dict[str, str]
) -> None:
    answers = iter([clubs])

    def read_clubs() -> dict[str, str]:
        try:
            return next(answers)
        except StopIteration:
            raise ClubMapError("a mistake in the file") from None

    website.pages[LATEST] = links("b-1")
    running = Scraper(approved("abola"), read_clubs, fetcher, ListPublisher(), clock)
    running.check()
    report, _ = running.check()
    # All club pages answer 404. This error is there only once.
    assert report.error is not None
    assert report.error.startswith("a mistake in the file; ")
    assert report.error.count("404") == 1


# A whole day


class NewsDay:
    """A website with a new article every 20 minutes, on the page of one or two of 18 clubs."""

    CLUBS = tuple(f"/futebol/clube-{number}" for number in range(18))
    EVERY, SLOW = 20 * 60.0, 240.0
    COUNT = 72

    def __init__(self, clock: FakeClock) -> None:
        self.clock = clock
        self.problem: Callable[[float, str], httpx.Response | None] = lambda now, path: None

    def clubs_of(self, number: int) -> set[str]:
        """Each sixth article is about a game of two clubs."""
        first = number * 5 % 18
        return {self.CLUBS[n % 18] for n in ((first, first + 1) if number % 6 == 0 else (first,))}

    def __call__(self, request: httpx.Request) -> httpx.Response:
        path, now = request.url.path, self.clock.monotonic()
        if answer := self.problem(now, path):
            return answer
        if path == LATEST:
            return self.page(self.published(now)[-15:])
        if path in self.CLUBS:
            # A club page shows an article some minutes after the latest news.
            numbers = self.published(now - self.SLOW)
            return self.page([n for n in numbers if path in self.clubs_of(n)][-10:])
        return httpx.Response(200, content=fixture("abola", "article"))

    def published(self, now: float) -> list[int]:
        # The old articles have numbers below 100.
        new = min(self.COUNT, max(0, int(now // self.EVERY)))
        return [*range(64, 100), *range(100, 100 + new)]

    def page(self, numbers: list[int]) -> httpx.Response:
        return links(*(f"artigo-{number}" for number in reversed(numbers)))


def test_a_day_with_an_outage_and_a_429_loses_no_news(clock: FakeClock) -> None:
    clock.start = datetime(2026, 7, 1, 7, tzinfo=UTC)
    day = NewsDay(clock)
    website = FakeWebsite(clock)
    website.pages |= {path: day for path in (LATEST, *day.CLUBS)}
    website.pages |= {f"/noticias/artigo-{number}": day for number in range(64, 172)}
    too_many: list[float] = []

    def problem(now: float, path: str) -> httpx.Response | None:
        if 4 * HOUR <= now < 5.5 * HOUR:
            return httpx.Response(503)
        if now >= 9 * HOUR and path.startswith("/noticias/") and not too_many:
            too_many.append(now)
            return httpx.Response(429, headers={"Retry-After": "1800"})
        if now < 12 * HOUR and path == "/noticias/artigo-110":
            return BROKEN
        return None

    day.problem = problem
    publisher = ListPublisher()
    fetcher = Fetcher(
        approved("abola"), httpx.Client(transport=httpx.MockTransport(website)), clock
    )
    clubs = {path.rpartition("/")[2]: SITE + path for path in day.CLUBS}
    scraper = Scraper(approved("abola"), lambda: clubs, fetcher, publisher, clock)
    checks = 0
    while clock.passed < 30 * HOUR:
        clock.sleep(scraper.check()[1])
        checks += 1

    # Every article arrives with all its clubs, and it is sent only once.
    expected = {
        f"{SITE}/noticias/artigo-{n}": tuple(sorted(c.rpartition("/")[2] for c in day.clubs_of(n)))
        for n in range(64, 172)
    }
    assert {a.url: a.tags for a in publisher.articles} == expected
    assert len(publisher.articles) == len(expected)

    requests = Counter(website.paths())
    assert too_many
    assert requests["/noticias/artigo-110"] == 4  # Three tries, and one more after a day.
    # Without problems, each check reads two pages, and the club pages twice for each news.
    assert len(website.requests) < 2 * checks + 2 * 18 * (day.COUNT + 1) + len(expected)
    # The outage: never more than the four tries of one page in a check.
    outage = [t for t in website.times if 4 * HOUR <= t < 5.5 * HOUR]
    assert len(outage) < 40
    # After the 429, the website gets the rest it asked for.
    assert not [t for t in website.times if too_many[0] < t < too_many[0] + 1800]
    assert all(b - a >= 5 for a, b in zip(website.times, website.times[1:], strict=False))
