"""Reads pages politely: robots.txt, pauses, retries, and only approved hosts."""

import codecs
import logging
from collections.abc import Mapping
from dataclasses import dataclass
from datetime import UTC
from email.utils import parsedate_to_datetime
from urllib.parse import urljoin, urlsplit

import httpx

from sports_news.clock import Clock
from sports_news.errors import (
    BlockedError,
    FetchError,
    ForbiddenUrlError,
    RateLimitedError,
    SourceNotApprovedError,
)
from sports_news.robots import Robots
from sports_news.sources import Source

AGENT = "sports-news-scraper"
USER_AGENT = f"{AGENT}/0.1 (+https://github.com/RicardoPinheiro03/sports-news-scraper)"
MIN_PAUSE = 5.0
TIMEOUT = 10.0
MAX_RETRIES = 3
MAX_REDIRECTS = 5
MAX_BYTES = 5_000_000

log = logging.getLogger(__name__)


@dataclass(frozen=True)
class Page:
    url: str
    body: bytes
    charset: str | None
    validators: Mapping[str, str]
    """Headers that ask the website for changes only, for the next request."""


@dataclass(frozen=True)
class _Answer:
    status: int
    headers: httpx.Headers
    body: bytes
    charset: str | None


class Fetcher:
    def __init__(
        self, source: Source, client: httpx.Client, clock: Clock, pause: float = MIN_PAUSE
    ) -> None:
        if not source.approved:
            raise SourceNotApprovedError(f"{source.name} is not approved in docs/SOURCES.md")
        self._source = source
        self._client = client
        self._clock = clock
        self._pause = max(pause, MIN_PAUSE)
        self._last_request: float | None = None
        self._robots: dict[str, Robots] = {}

    def forget_robots(self) -> None:
        """Read robots.txt again before the next page. Call it at the start of each check."""
        self._robots.clear()

    def get(self, url: str, validators: Mapping[str, str] | None = None) -> Page | None:
        """Read one page. The result is None when the page did not change (304)."""
        for _ in range(MAX_REDIRECTS + 1):
            self._check_address(url)
            if not self._robots_for(url).allows(url):
                raise ForbiddenUrlError(f"robots.txt does not allow {url}")
            answer = self._request(url, validators or {})
            if answer.status == 304:
                return None
            if location := _redirect(answer):
                url = urljoin(url, location)
                continue
            if answer.status != 200:
                raise FetchError(f"{url} answered {answer.status}")
            found = {
                "If-None-Match": answer.headers.get("ETag"),
                "If-Modified-Since": answer.headers.get("Last-Modified"),
            }
            kept = {name: value for name, value in found.items() if value}
            return Page(url, answer.body, answer.charset, kept)
        raise FetchError(f"too many redirects, the last one to {url}")

    def _check_address(self, url: str) -> None:
        try:
            parts = urlsplit(url)
            allowed = (
                parts.scheme == "https"
                and parts.hostname in self._source.hosts
                and parts.port in (None, 443)
                and parts.username is None
            )
        except ValueError:
            allowed = False
        if not allowed:
            raise ForbiddenUrlError(f"address not allowed: {url}")

    def _robots_for(self, url: str) -> Robots:
        host = urlsplit(url).netloc.lower()
        if host not in self._robots:
            self._robots[host] = Robots(self._read_robots(host), AGENT)
        return self._robots[host]

    def _read_robots(self, host: str) -> str:
        url = f"https://{host}/robots.txt"
        for _ in range(MAX_REDIRECTS + 1):
            self._check_address(url)
            answer = self._request(url, {})
            if location := _redirect(answer):
                url = urljoin(url, location)
                continue
            if answer.status == 200:
                return answer.body.decode("utf-8", errors="replace")
            if answer.status in (404, 410):
                return ""  # The website has no rules.
            raise FetchError(f"can't read {url}: it answered {answer.status}")
        raise FetchError(f"too many redirects for robots.txt of {host}")

    def _request(self, url: str, headers: Mapping[str, str]) -> _Answer:
        """Send one request, and try again after a timeout, a lost connection or a 5xx."""
        for attempt in range(MAX_RETRIES + 1):
            if attempt:
                self._clock.sleep(MIN_PAUSE * 2**attempt)
            self._wait_for_turn()
            try:
                answer = self._send(url, headers)
            except httpx.TransportError as error:
                problem = f"{type(error).__name__}: {error}"
            else:
                if answer.status in (401, 403):
                    raise BlockedError(f"{url} answered {answer.status}")
                if answer.status == 429:
                    raise RateLimitedError(f"{url} answered 429", self._retry_after(answer))
                if answer.status < 500:
                    return answer
                problem = f"status {answer.status}"
            log.warning("request %d of %s failed: %s", attempt + 1, url, problem)
        raise FetchError(f"can't read {url}: {problem}")

    def _send(self, url: str, headers: Mapping[str, str]) -> _Answer:
        deadline = self._clock.monotonic() + TIMEOUT
        with self._client.stream(
            "GET",
            url,
            headers={"User-Agent": USER_AGENT, **headers},
            timeout=TIMEOUT,
            follow_redirects=False,
        ) as response:
            body = bytearray()
            for chunk in response.iter_bytes():
                body += chunk
                if len(body) > MAX_BYTES:
                    raise FetchError(f"{url} is larger than {MAX_BYTES} bytes")
                if self._clock.monotonic() > deadline:
                    raise httpx.ReadTimeout("the whole answer took too long")
            return _Answer(
                response.status_code, response.headers, bytes(body), _charset(response, body)
            )

    def _wait_for_turn(self) -> None:
        delays = [robots.crawl_delay for robots in self._robots.values()]
        if self._last_request is not None:
            passed = self._clock.monotonic() - self._last_request
            remaining = max(self._pause, *delays, 0.0) - passed
            if remaining > 0:
                self._clock.sleep(remaining)
        self._last_request = self._clock.monotonic()

    def _retry_after(self, answer: _Answer) -> float | None:
        value = answer.headers.get("Retry-After", "").strip()
        if value.isascii() and value.isdigit():
            return float(value)
        try:
            when = parsedate_to_datetime(value)
        except ValueError:
            return None
        if when.tzinfo is None:
            when = when.replace(tzinfo=UTC)
        return max(0.0, (when - self._clock.now()).total_seconds())


def _redirect(answer: _Answer) -> str | None:
    if answer.status in (301, 302, 303, 307, 308):
        location: str | None = answer.headers.get("Location")
        return location
    return None


def _charset(response: httpx.Response, body: bytearray) -> str | None:
    """The encoding of the page. None means that the page itself must say it."""
    if name := response.charset_encoding:
        try:
            return codecs.lookup(name).name
        except LookupError:
            log.warning("unknown encoding in the answer: %r", name)
    try:
        body.decode("utf-8")
    except UnicodeDecodeError:
        return None
    return "utf-8"
