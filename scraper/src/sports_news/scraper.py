"""Checks one website again and again, and publishes the new articles of all its clubs."""

import logging
from collections.abc import Callable, Iterator, Mapping
from dataclasses import dataclass, field
from itertools import zip_longest

from sports_news.clock import Clock
from sports_news.errors import (
    BlockedError,
    ClubMapError,
    LayoutError,
    PublishError,
    RateLimitedError,
    ScraperError,
    TemporaryError,
)
from sports_news.fetcher import Fetcher
from sports_news.models import LISBON, CheckReport
from sports_news.parser import parse_article, parse_club_page, parse_list
from sports_news.publisher import Publisher
from sports_news.sources import Source

MIN_INTERVAL = 300.0
MAX_INTERVAL = 3600.0
BLOCKED_WAIT = 24 * 3600.0
NIGHT_HOURS = range(0, 7)
NIGHT_FACTOR = 3
MAX_ATTEMPTS = 3
LATER = 3600.0
MUCH_LATER = 7 * 24 * 3600.0

log = logging.getLogger(__name__)


@dataclass
class _ListPage:
    """A page with links to articles, as it was the last time."""

    url: str
    articles: dict[str, str] = field(default_factory=dict)
    """Address -> title in the list. The newest article is first."""
    validators: Mapping[str, str] = field(default_factory=dict)
    due: bool = True
    """It still has to be read, because there is news or the last try failed."""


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
        self._seen: dict[str, tuple[str, frozenset[str]]] = {}
        """Articles that are done: address -> title in the list, and clubs."""
        self._attempts: dict[tuple[str, str, str], int] = {}
        """Failures of an article: (address, title in the list, kind of failure) -> count."""
        self._not_before: dict[tuple[str, str], float] = {}
        """Articles that often failed: when to try them again."""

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
            self._collect(report)
            self._slowdown = max(1.0, self._slowdown / 2)
        except BlockedError as error:
            _add_error(report, str(error))
            wait = BLOCKED_WAIT
        except LayoutError as error:
            _add_error(report, str(error))
            self._slow_down()
        except RateLimitedError as error:
            _add_error(report, str(error))
            self._slow_down()
            wait = max(error.retry_after or 0.0, self._next_interval())
        except ScraperError as error:
            _add_error(report, str(error))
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
        except (BlockedError, RateLimitedError):
            raise
        except ScraperError as error:
            return str(error)
        return len(page.articles)

    def _collect(self, report: CheckReport) -> None:
        self._load_clubs(report)
        self._fetcher.forget_robots()
        latest_problem = self._look_for_news()
        self._read_club_pages(report)
        articles = self._join()
        report.found = len(articles)
        self._forget_old(articles)
        for url, listed in articles.items():
            self._collect_article(url, listed, report)
        if latest_problem:
            raise latest_problem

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

    def _look_for_news(self) -> LayoutError | None:
        """When the latest news has something new, all club pages must be read."""
        before = dict(self._latest.articles)
        problem = None
        try:
            changed = self._refresh(self._latest, None)
        except LayoutError as error:
            # This page only saves requests. Without it, read the club pages at every check.
            problem = error
            changed = True
            news = True
        else:
            news = any(before.get(url) != title for url, title in self._latest.articles.items())
        if changed and news:
            for page in self._clubs.values():
                page.due = True
        return problem

    def _read_club_pages(self, report: CheckReport) -> None:
        due = [(club, page) for club, page in self._clubs.items() if page.due]
        problems: list[ScraperError] = []
        for club, page in due:
            try:
                self._refresh(page, club)
            except (BlockedError, RateLimitedError):
                raise
            except ScraperError as error:
                # One wrong address must not stop the other clubs.
                problems.append(error)
                _add_error(report, f"{club}: {error}")
        if problems and len(problems) == len(self._clubs):
            report.error = None  # The error below says the same.
            raise problems[0]

    def _refresh(self, page: _ListPage, club: str | None) -> bool:
        """Read a list again. The result is False when it did not change."""
        # Without a good end, the next request asks for the full page.
        validators, page.validators = page.validators, {}
        answer = self._fetcher.get(page.url, validators)
        if answer is None:
            page.validators = validators
            page.due = False
            return False
        if club is None:
            page.articles = parse_list(self._source, answer)
        else:
            page.articles = parse_club_page(self._source, answer, page.url)
        page.validators = answer.validators
        page.due = False
        return True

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

    def _forget_old(self, articles: Mapping[str, _Listed]) -> None:
        self._seen = {url: done for url, done in self._seen.items() if url in articles}
        self._attempts = {key: n for key, n in self._attempts.items() if key[0] in articles}
        self._not_before = {key: t for key, t in self._not_before.items() if key[0] in articles}

    def _collect_article(self, url: str, listed: _Listed, report: CheckReport) -> None:
        """Read and publish one article, if it is new, or has a new title or a new club."""
        old_title, old_clubs = self._seen.get(url, (None, frozenset[str]()))
        if old_title in listed.titles and listed.clubs <= old_clubs:
            return
        title = listed.titles[0]
        done = (title, old_clubs | listed.clubs)
        if self._clock.monotonic() < self._not_before.get((url, title), 0.0):
            return
        try:
            page = self._fetcher.get(url)
            if page is None:
                raise ScraperError(f"{url} answered 304 to a normal request")
            article = parse_article(self._source, page, url, done[1], self._clock.now())
            self._publisher.publish(article)
        except BlockedError:
            report.failed += 1
            # The club pages still work. So the second time, this article is the problem.
            if self._count_failure(url, title, "blocked") >= 2:
                self._not_before[(url, title)] = self._clock.monotonic() + MUCH_LATER
            raise
        except (RateLimitedError, PublishError):
            report.failed += 1
            raise
        except TemporaryError as error:
            report.failed += 1
            log.error("article failed, and we try it again later: %s", error)
            if self._count_failure(url, title, "temporary") >= MAX_ATTEMPTS:
                self._not_before[(url, title)] = self._clock.monotonic() + LATER
        except Exception as error:
            report.failed += 1
            reason = str(error) if isinstance(error, ScraperError) else type(error).__name__
            log.error("article failed: %s: %s", url, reason)
            # Do not request a broken article at every check, forever.
            if self._count_failure(url, title, "broken") >= MAX_ATTEMPTS:
                self._seen[url] = done
        else:
            report.new += 1
            self._seen[url] = done

    def _count_failure(self, url: str, title: str, kind: str) -> int:
        """Count each kind alone, so that an outage does not use up the tries of a broken page."""
        key = (url, title, kind)
        self._attempts[key] = self._attempts.get(key, 0) + 1
        return self._attempts[key]

    def _slow_down(self) -> None:
        self._slowdown = min(self._slowdown * 2, MAX_INTERVAL / MIN_INTERVAL)

    def _next_interval(self) -> float:
        interval = self._interval * self._slowdown
        if self._clock.now().astimezone(LISBON).hour in NIGHT_HOURS:
            interval *= NIGHT_FACTOR
        return interval


def _add_error(report: CheckReport, text: str) -> None:
    report.error = f"{report.error}; {text}" if report.error else text
