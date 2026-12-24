"""Checks one club page again and again, and publishes its new articles."""

import logging
from collections.abc import Mapping

from sports_news.clock import Clock
from sports_news.errors import (
    BlockedError,
    LayoutError,
    PublishError,
    RateLimitedError,
    ScraperError,
    TemporaryError,
)
from sports_news.fetcher import Fetcher
from sports_news.models import LISBON, CheckReport
from sports_news.parser import parse_article, parse_club_page
from sports_news.publisher import Publisher
from sports_news.sources import Source, club_page

MIN_INTERVAL = 300.0
MAX_INTERVAL = 3600.0
BLOCKED_WAIT = 24 * 3600.0
NIGHT_HOURS = range(0, 7)
NIGHT_FACTOR = 3
MAX_ATTEMPTS = 3
LATER = 3600.0
MUCH_LATER = 7 * 24 * 3600.0

log = logging.getLogger(__name__)


class Scraper:
    def __init__(
        self,
        source: Source,
        club: str,
        fetcher: Fetcher,
        publisher: Publisher,
        clock: Clock,
        interval: float = MIN_INTERVAL,
    ) -> None:
        self._source = source
        self._club = club
        self._page_url = club_page(source, club)
        self._fetcher = fetcher
        self._publisher = publisher
        self._clock = clock
        self._interval = max(interval, MIN_INTERVAL)
        self._slowdown = 1.0
        self._seen: dict[str, str] = {}
        """Articles of the last check that are done: address -> title in the list."""
        self._attempts: dict[tuple[str, str, str], int] = {}
        """Failures of an article: (address, title in the list, kind of failure) -> count."""
        self._not_before: dict[tuple[str, str], float] = {}
        """Articles that often failed: when to try them again."""
        self._validators: Mapping[str, str] = {}

    def run_forever(self) -> None:
        while True:
            _, wait = self.check()
            log.info("next check in %.0f seconds", wait)
            self._clock.sleep(wait)

    def check(self) -> tuple[CheckReport, float]:
        """Check the club page once. Also give the seconds to wait before the next check."""
        now = self._clock.now()
        report = CheckReport(website=self._source.name, started_at=now, ended_at=now)
        wait: float | None = None
        try:
            self._collect(report)
            self._slowdown = max(1.0, self._slowdown / 2)
        except BlockedError as error:
            report.error = str(error)
            wait = BLOCKED_WAIT
        except LayoutError as error:
            report.error = str(error)
            self._slow_down()
        except RateLimitedError as error:
            report.error = str(error)
            self._slow_down()
            wait = max(error.retry_after or 0.0, self._next_interval())
        except ScraperError as error:
            report.error = str(error)
        except Exception as error:
            # The loop must go on. Show only the type, because the text can come from the page.
            report.error = f"unexpected {type(error).__name__}"
        report.ended_at = self._clock.now()
        level = logging.ERROR if report.error or report.failed else logging.INFO
        log.log(level, "check finished: %s", report.model_dump_json())
        return report, self._next_interval() if wait is None else wait

    def _collect(self, report: CheckReport) -> None:
        self._fetcher.forget_robots()
        # Keep them only when this check ends well. If not, a 304 would hide unfinished articles.
        validators, self._validators = self._validators, {}
        page = self._fetcher.get(self._page_url, validators)
        if page is None:
            self._validators = validators
            return
        listed = parse_club_page(self._source, page)
        report.found = len(listed)
        self._seen = {url: title for url, title in self._seen.items() if url in listed}
        self._attempts = {key: n for key, n in self._attempts.items() if key[0] in listed}
        self._not_before = {key: t for key, t in self._not_before.items() if key[0] in listed}

        # The newest article is first on the page. Publish the oldest one first.
        for url, title in reversed(listed.items()):
            if self._seen.get(url) == title:
                continue
            if self._clock.monotonic() < self._not_before.get((url, title), 0.0):
                continue
            try:
                self._collect_article(url)
            except BlockedError:
                report.failed += 1
                # The club page still works. So the second time, this article is the problem.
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
                    self._seen[url] = title
            else:
                report.new += 1
                self._seen[url] = title

        if all(self._seen.get(url) == title for url, title in listed.items()):
            self._validators = page.validators

    def _collect_article(self, url: str) -> None:
        page = self._fetcher.get(url)
        if page is None:
            raise ScraperError(f"{url} answered 304 to a normal request")
        article = parse_article(self._source, page, url, self._club, self._clock.now())
        self._publisher.publish(article)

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
