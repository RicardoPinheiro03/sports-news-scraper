"""Checks one website again and again, and publishes the new articles of all its clubs."""

import logging
from collections import deque
from collections.abc import Callable, Iterator, Mapping
from dataclasses import dataclass, field
from itertools import zip_longest

from sports_news.clock import Clock
from sports_news.errors import (
    BlockedError,
    ClubMapError,
    FetchError,
    LayoutError,
    PublishError,
    RateLimitedError,
    RobotsError,
    ScraperError,
    TemporaryError,
)
from sports_news.fetcher import Fetcher
from sports_news.memory import Failure, Memory
from sports_news.models import LISBON, CheckReport
from sports_news.parser import parse_article, parse_club_page, parse_list
from sports_news.publisher import Publisher
from sports_news.sources import Source

MIN_INTERVAL = 300.0
MAX_INTERVAL = 3600.0
BLOCKED_WAIT = 24 * 3600.0
NIGHT_HOURS = range(0, 7)
NIGHT_FACTOR = 3
MAX_TEMPORARY = 2
"""After this many pages in a row without a good answer, the whole website has a problem."""

log = logging.getLogger(__name__)


@dataclass
class _ListPage:
    """A page with links to articles, as it was the last time."""

    url: str
    articles: dict[str, str] = field(default_factory=dict)
    """Address -> title in the list. The newest article is first."""
    validators: Mapping[str, str] = field(default_factory=dict)
    due: int = 1
    """How many times it still has to be read. A failed try does not count."""


@dataclass
class _Listed:
    """One article, joined from all club pages that show it."""

    titles: list[str]
    clubs: set[str]


class Scraper:
    def __init__(
        self,
        source: Source,
        read_clubs: Callable[[], Mapping[str, str]],
        fetcher: Fetcher,
        publisher: Publisher,
        clock: Clock,
        interval: float = MIN_INTERVAL,
    ) -> None:
        self._source = source
        self._read_clubs = read_clubs
        self._fetcher = fetcher
        self._publisher = publisher
        self._clock = clock
        self._interval = max(interval, MIN_INTERVAL)
        self._slowdown = 1.0
        self._latest = _ListPage(source.latest)
        self._clubs: dict[str, _ListPage] = {}
        self._memory = Memory(clock)
        self._temporary_in_a_row = 0

    def run_forever(self) -> None:
        while True:
            _, wait = self.check()
            log.info("next check in %.0f seconds", wait)
            self._clock.sleep(wait)

    def check(self) -> tuple[CheckReport, float]:
        """Check the website once. Also give the seconds to wait before the next check."""
        now = self._clock.now()
        report = CheckReport(website=self._source.name, started_at=now, ended_at=now)
        wait: float | None = None
        try:
            if self._collect(report):
                self._slowdown = max(1.0, self._slowdown / 2)
            else:
                self._slow_down()
        except BlockedError as error:
            _add_error(report, str(error))
            wait = BLOCKED_WAIT
        except RateLimitedError as error:
            _add_error(report, str(error))
            self._slow_down()
            wait = max(error.retry_after or 0.0, self._next_interval())
        except ScraperError as error:
            _add_error(report, str(error))
            if _is_page_problem(error) or isinstance(error, TemporaryError):
                self._slow_down()
        except Exception as error:
            # The loop must go on. Show only the type, because the text can come from the page.
            _add_error(report, f"unexpected {type(error).__name__}")
        report.ended_at = self._clock.now()
        level = logging.ERROR if report.error or report.failed else logging.INFO
        log.log(level, "check finished: %s", report.model_dump_json())
        self._send_report(report)
        return report, self._next_interval() if wait is None else wait

    def _send_report(self, report: CheckReport) -> None:
        """A report that nobody gets is not a reason to stop."""
        try:
            self._publisher.report(report)
        except Exception as error:
            reason = str(error) if isinstance(error, PublishError) else type(error).__name__
            log.warning("can't send the check report: %s", reason)

    def list_pages(self) -> Iterator[tuple[str, int | str]]:
        """Read the page with the latest news and each club page. Give the number of articles."""
        self._fetcher.forget_robots()
        yield "latest news", self._count(self._latest, None)
        for club, url in self._read_clubs().items():
            yield club, self._count(_ListPage(url), club)

    def _count(self, page: _ListPage, club: str | None) -> int | str:
        try:
            self._refresh(page, club)
        except ScraperError as error:
            if self._must_stop(error):
                raise
            return str(error)
        self._temporary_in_a_row = 0
        return len(page.articles)

    def _collect(self, report: CheckReport) -> bool:
        """Do one check. The result is False when the website looks changed or broken."""
        self._temporary_in_a_row = 0
        self._load_clubs(report)
        self._fetcher.forget_robots()
        latest_is_good = self._look_for_news(report)
        clubs_are_good = self._read_club_pages(report)
        articles = self._join()
        report.found = len(articles)
        listed = [(url, title) for url, item in articles.items() for title in item.titles]
        self._memory.update_listed([*listed, *((page.url, "") for page in self._clubs.values())])
        return self._collect_articles(articles, report) and latest_is_good and clubs_are_good

    def _load_clubs(self, report: CheckReport) -> None:
        """Use the newest club map. A mistake in the file does not stop a running scraper."""
        try:
            clubs = self._read_clubs()
        except ClubMapError as error:
            if not self._clubs:
                raise
            _add_error(report, str(error))
            return
        old = self._clubs
        self._clubs = {
            club: old[club] if club in old and old[club].url == url else _ListPage(url)
            for club, url in clubs.items()
        }

    def _look_for_news(self, report: CheckReport) -> bool:
        """When the latest news has something new, all club pages must be read.

        The result is False when this page has a problem. It only saves requests, so without it
        we read the club pages at every check.
        """
        try:
            self._refresh(self._latest, None)
        except ScraperError as error:
            if not _is_page_problem(error):
                raise
            _add_error(report, f"latest news: {error}")
            for page in self._clubs.values():
                page.due = max(page.due, 1)
            return False
        if self._memory.has_news(self._latest.articles):
            for page in self._clubs.values():
                # Now and at the next check, because a club page can be slower than this page.
                page.due = 2
        return True

    def _read_club_pages(self, report: CheckReport) -> bool:
        """The result is False when so many pages fail that the whole website has a problem."""
        clubs = [item for item in self._clubs.items() if not self._is_skipped(*item, report)]
        waiting = deque(item for item in clubs if item[1].due)
        others = deque(item for item in clubs if not item[1].due)
        all_due = not others
        first_error = report.error
        problems: list[ScraperError] = []
        broken: list[_ListPage] = []
        good = 0
        # A club that did not answer an hour ago still counts as failed.
        silent = sum(
            self._memory.waits_for(page.url, "") is Failure.TEMPORARY
            for page in self._clubs.values()
        )
        while waiting:
            club, page = waiting.popleft()
            known = self._memory.has_used_tries(page.url, "", Failure.TEMPORARY)
            try:
                self._refresh(page, club)
            except ScraperError as error:
                if self._must_stop(error, known):
                    self._mark_failure(page.url, "", error)
                    self._mark_broken(broken, silent + len(problems) + 1, good)
                    self._is_skipped(club, page, report)
                    raise
                if _is_page_problem(error):
                    broken.append(page)
                else:
                    self._mark_failure(page.url, "", error)
                # One wrong address must not stop the other clubs.
                problems.append(error)
                _add_error(report, f"{club}: {error}")
            else:
                good += 1
                self._temporary_in_a_row = 0
                self._memory.mark_good(page.url, "")
            if broken and good < silent + len(problems) and not waiting and others:
                # Is it these pages, or the whole website? Read others to find out.
                others[0][1].due = 1
                waiting.append(others.popleft())
        if problems and len(problems) == len(clubs):
            report.error = first_error  # The error below says the same.
            if all_due or not broken:
                raise problems[0]
            # The extra reads found this out. Articles from the good pages before must not wait.
            _add_error(report, str(problems[0]))
        return self._mark_broken(broken, silent + len(problems), good)

    def _mark_broken(self, broken: list[_ListPage], failed: int, good: int) -> bool:
        """Count a failure for each broken page, but only if as many clubs work as fail.

        When more of them fail, the whole website probably has a problem. It can end soon, so no
        club has to wait a day for it. The result is then False.
        """
        if broken and failed > good:
            return False
        for page in broken:
            self._memory.mark_failed(page.url, "", Failure.BROKEN)
        return True

    def _is_skipped(self, club: str, page: _ListPage, report: CheckReport) -> bool:
        """A club page that failed too often must wait. The report says so."""
        wait = self._memory.wait_time(page.url, "")
        if wait:
            _add_error(report, f"{club}: skipped for {wait / 3600:.1f} hours after many failures")
        return wait > 0

    def _mark_failure(self, url: str, title: str, error: Exception) -> None:
        if isinstance(error, BlockedError):
            # The other pages still work. So the second time, this page is the problem.
            self._memory.mark_failed(url, title, Failure.BLOCKED)
        elif isinstance(error, (TemporaryError, RobotsError)):
            self._memory.mark_failed(url, title, Failure.TEMPORARY)
        elif not isinstance(error, (RateLimitedError, PublishError)):
            # Do not request a missing or changed page at every check, forever.
            self._memory.mark_failed(url, title, Failure.BROKEN)

    def _must_stop(self, error: Exception, known: bool = False) -> bool:
        """True when the next page would probably fail too.

        A known problem is a page that has already used its tries without an answer. It says
        nothing about the other pages. If it counted, two such pages could stop every check.
        """
        if isinstance(error, TemporaryError):
            if known:
                return False
            self._temporary_in_a_row += 1
            return self._temporary_in_a_row >= MAX_TEMPORARY
        self._temporary_in_a_row = 0  # The website did answer.
        return isinstance(error, (BlockedError, RateLimitedError, RobotsError, PublishError))

    def _refresh(self, page: _ListPage, club: str | None) -> None:
        """Read a list again. It stays as it is when the website says that nothing changed."""
        # Without a good end, the next request asks for the full page.
        validators, page.validators = page.validators, {}
        answer = self._fetcher.get(page.url, validators)
        if answer is None:
            page.validators = validators
        else:
            if club is None:
                page.articles = parse_list(self._source, answer)
            else:
                page.articles = parse_club_page(self._source, answer, page.url)
            page.validators = answer.validators
        page.due = max(0, page.due - 1)

    def _join(self) -> dict[str, _Listed]:
        """Join the club pages, so that an article on two of them is one article with two tags.

        The oldest articles are first. The clubs take turns, so that no club waits for another.
        """
        joined: dict[str, _Listed] = {}
        columns = [
            [(club, url, title) for url, title in reversed(page.articles.items())]
            for club, page in self._clubs.items()
        ]
        for row in zip_longest(*columns):
            for item in row:
                if item is None:
                    continue
                club, url, title = item
                listed = joined.setdefault(url, _Listed([], set()))
                listed.clubs.add(club)
                if title not in listed.titles:
                    listed.titles.append(title)
        return joined

    def _collect_articles(self, articles: Mapping[str, _Listed], report: CheckReport) -> bool:
        """The result is False when no article could be read, because the layout changed.

        One such article is not enough, because it can be a page with only a video.
        """
        unreadable: list[str] = []
        try:
            for url, listed in articles.items():
                self._collect_article(url, listed, report, unreadable)
        finally:
            if unreadable:
                text = f"{len(unreadable)} articles with an unknown layout, first {unreadable[0]}"
                _add_error(report, text)
        return len(unreadable) < 2 or len(unreadable) < report.new + report.failed

    def _collect_article(
        self, url: str, listed: _Listed, report: CheckReport, unreadable: list[str]
    ) -> None:
        """Read and publish one article, if it is new, or has a new title or a new club."""
        title = listed.titles[0]
        if self._memory.was_sent(url, listed.titles, listed.clubs):
            return
        if self._memory.wait_time(url, title):
            return
        # Keep the tag of a club page that the article has left, but not of a club that is gone.
        clubs = listed.clubs | (self._memory.sent_clubs(url) & self._clubs.keys())
        known = self._memory.has_used_tries(url, title, Failure.TEMPORARY)
        try:
            page = self._fetcher.get(url)
            if page is None:
                raise FetchError(f"{url} answered 304 to a normal request")
            article = parse_article(self._source, page, url, clubs, self._clock.now())
            self._publisher.publish(article)
        except Exception as error:
            report.failed += 1
            if isinstance(error, LayoutError):
                unreadable.append(url)
            reason = str(error) if isinstance(error, ScraperError) else type(error).__name__
            log.error("article failed, and we try it again later: %s: %s", url, reason)
            self._mark_failure(url, title, error)
            if self._must_stop(error, known):
                raise
        else:
            report.new += 1
            self._temporary_in_a_row = 0
            self._memory.mark_good(url, title)
            self._memory.mark_sent(url, listed.titles, clubs)

    def _slow_down(self) -> None:
        self._slowdown = min(self._slowdown * 2, MAX_INTERVAL / MIN_INTERVAL)

    def _next_interval(self) -> float:
        interval = self._interval * self._slowdown
        if self._clock.now().astimezone(LISBON).hour in NIGHT_HOURS:
            interval *= NIGHT_FACTOR
        return interval


def _is_page_problem(error: ScraperError) -> bool:
    """This page is gone or changed. Other errors are about the whole website, or about us."""
    whole_website = (BlockedError, RateLimitedError, TemporaryError, RobotsError)
    return isinstance(error, (LayoutError, FetchError)) and not isinstance(error, whole_website)


def _add_error(report: CheckReport, text: str) -> None:
    report.error = f"{report.error}; {text}" if report.error else text
