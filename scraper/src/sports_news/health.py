"""Tells Docker or Kubernetes that the scraper still works.

While `sports-news run` waits, it writes "I am fine until <time>" to a small file.
`python -m sports_news.health` reads it. It is not a part of `sports-news`, because that loads all
libraries, and this check runs every minute.
"""

import contextlib
import logging
import os
import sys
import tempfile
from collections.abc import Mapping
from datetime import datetime, timedelta
from pathlib import Path

from sports_news.clock import Clock, SystemClock

PATH_VARIABLE = "SPORTS_NEWS_HEALTH_FILE"
DEFAULT_PATH = "/tmp/sports-news-health"  # noqa: S108 - the only writable folder in the container
GRACE = 600.0
"""Extra seconds for the work after a wait: a request with all its tries, parsing and sending."""

log = logging.getLogger(__name__)


def health_path(environ: Mapping[str, str]) -> Path:
    return Path(environ.get(PATH_VARIABLE) or DEFAULT_PATH)


class HealthFile:
    def __init__(self, path: Path, clock: Clock) -> None:
        self._path = path
        self._clock = clock

    def beat(self, valid_for_seconds: float) -> None:
        """Say that all is well for the next wait of this length, plus the grace time.

        A problem only goes to the log, because it must never stop the scraper.
        """
        try:
            until = self._clock.now() + timedelta(seconds=valid_for_seconds + GRACE)
            self._write(until.isoformat())
        except (OSError, OverflowError, ValueError) as error:
            log.warning("can't write the health file %s: %s", self._path, error)

    def is_healthy(self) -> bool:
        """False when the time has passed, or the file is missing or broken."""
        try:
            until = datetime.fromisoformat(self._path.read_text(encoding="ascii").strip())
        except (OSError, ValueError):
            return False
        # A time without an offset can't be compared with the clock.
        return until.tzinfo is not None and self._clock.now() <= until

    def _write(self, text: str) -> None:
        """Replace the file in one step, so that a reader never sees half of it."""
        handle, name = tempfile.mkstemp(dir=self._path.parent, prefix=f"{self._path.name}.")
        try:
            with os.fdopen(handle, "w", encoding="ascii") as file:
                file.write(text)
            os.replace(name, self._path)
        finally:
            with contextlib.suppress(OSError):
                os.unlink(name)  # It is still there only after a problem.


class HealthClock:
    """A clock that says "all is well" before each wait. A scraper that hangs becomes unhealthy."""

    def __init__(self, clock: Clock, health: HealthFile) -> None:
        self._clock = clock
        self._health = health

    def now(self) -> datetime:
        return self._clock.now()

    def monotonic(self) -> float:
        return self._clock.monotonic()

    def sleep(self, seconds: float) -> None:
        self._health.beat(seconds)
        self._clock.sleep(seconds)


def main() -> int:
    return 0 if HealthFile(health_path(os.environ), SystemClock()).is_healthy() else 1


if __name__ == "__main__":
    sys.exit(main())
