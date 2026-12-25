"""What a running scraper remembers between two checks. A restart forgets everything."""

from collections.abc import Iterable, Mapping
from dataclasses import dataclass, field
from enum import Enum

from sports_news.clock import Clock

HOUR = 3600.0
DAY = 24 * HOUR
KEEP = DAY
"""How long an entry stays after the website listed it for the last time."""


class Failure(Enum):
    """A kind of failure: how many times to try, and how long to wait after that."""

    BLOCKED = (2, 7 * DAY)
    TEMPORARY = (3, HOUR)
    BROKEN = (3, DAY)

    def __init__(self, tries: int, wait: float) -> None:
        self.tries = tries
        self.wait = wait


@dataclass
class _Sent:
    clubs: frozenset[str]
    titles: set[str]


@dataclass
class _Tries:
    # Each kind counts alone, so that an outage does not use up the tries of a broken page.
    failures: dict[Failure, int] = field(default_factory=dict)
    not_before: float = 0.0
    waits_for: Failure | None = None


class Memory:
    """Knows pages by their address and their title in the list.

    A page with a new title gets new tries. A club page has no title, so its title is "".
    """

    def __init__(self, clock: Clock) -> None:
        self._clock = clock
        self._latest: dict[tuple[str, str], float] = {}
        """When the page with the latest news showed this address and title for the last time."""
        self._listed: dict[tuple[str, str], float] = {}
        """The same for the club pages."""
        self._sent: dict[str, _Sent] = {}
        self._tries: dict[tuple[str, str], _Tries] = {}

    def has_news(self, latest: Mapping[str, str]) -> bool:
        """Remember the latest news, and say if something in it is new.

        One older list is not enough to compare with, because a website can switch between two
        saved versions of its page.
        """
        news = any(item not in self._latest for item in latest.items())
        self._latest = self._refresh(self._latest, latest.items())
        return news

    def update_listed(self, pages: Iterable[tuple[str, str]]) -> None:
        """Remember what the website lists now, and forget what it has not listed for a day."""
        self._listed = self._refresh(self._listed, pages)
        for url, sent in list(self._sent.items()):
            sent.titles = {title for title in sent.titles if (url, title) in self._listed}
            if not sent.titles:
                del self._sent[url]
        now = self._clock.monotonic()
        self._tries = {
            page: tries
            for page, tries in self._tries.items()
            if page in self._listed or now < tries.not_before
        }

    def _refresh(
        self, old: Mapping[tuple[str, str], float], pages: Iterable[tuple[str, str]]
    ) -> dict[tuple[str, str], float]:
        now = self._clock.monotonic()
        # First refresh, then forget. After a long stop, a page that is still listed must stay.
        seen = {**old, **dict.fromkeys(pages, now)}
        return {page: last for page, last in seen.items() if now - last < KEEP}

    def was_sent(self, url: str, titles: Iterable[str], clubs: Iterable[str]) -> bool:
        """True when the article was sent with all these titles and all these clubs."""
        sent = self._sent.get(url)
        return sent is not None and sent.titles.issuperset(titles) and sent.clubs.issuperset(clubs)

    def sent_clubs(self, url: str) -> frozenset[str]:
        sent = self._sent.get(url)
        return sent.clubs if sent else frozenset()

    def mark_sent(self, url: str, titles: Iterable[str], clubs: Iterable[str]) -> None:
        old = self._sent.get(url)
        self._sent[url] = _Sent(frozenset(clubs), {*titles, *(old.titles if old else ())})

    def mark_failed(self, url: str, title: str, kind: Failure) -> None:
        """Count a failure. After too many of one kind, the page must wait."""
        tries = self._tries.setdefault((url, title), _Tries())
        tries.failures[kind] = tries.failures.get(kind, 0) + 1
        if tries.failures[kind] >= kind.tries:
            tries.not_before = self._clock.monotonic() + kind.wait
            tries.waits_for = kind

    def mark_good(self, url: str, title: str) -> None:
        self._tries.pop((url, title), None)

    def wait_time(self, url: str, title: str) -> float:
        """Seconds until this page may be tried again. 0 means now."""
        tries = self._tries.get((url, title))
        return max(0.0, tries.not_before - self._clock.monotonic()) if tries else 0.0

    def has_used_tries(self, url: str, title: str, kind: Failure) -> bool:
        """True from the last allowed try until a good answer, also after the wait."""
        tries = self._tries.get((url, title))
        return tries is not None and tries.failures.get(kind, 0) >= kind.tries

    def waits_for(self, url: str, title: str) -> Failure | None:
        """The kind of failure that makes this page wait now."""
        return self._tries[url, title].waits_for if self.wait_time(url, title) else None
