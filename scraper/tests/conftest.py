from collections.abc import Callable
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from pathlib import Path

import httpx
import pytest

from sports_news.fetcher import Fetcher
from sports_news.models import Article, CheckReport
from sports_news.sources import SOURCES, Source

FIXTURES = Path(__file__).parent / "fixtures"
CLUB_MAP = Path(__file__).parents[1] / "config" / "clubs.toml"
Handler = Callable[[httpx.Request], httpx.Response]


class FakeClock:
    """Sleeping only moves the time forward."""

    def __init__(self, start: datetime = datetime(2026, 7, 1, 12, tzinfo=UTC)) -> None:
        self.start = start
        self.passed = 0.0
        self.sleeps: list[float] = []

    def now(self) -> datetime:
        return self.start + timedelta(seconds=self.passed)

    def monotonic(self) -> float:
        return self.passed

    def sleep(self, seconds: float) -> None:
        self.sleeps.append(seconds)
        self.passed += seconds


class FakeWebsite:
    """Answers from a dictionary of paths, and remembers the requests."""

    def __init__(self, clock: FakeClock) -> None:
        self.clock = clock
        self.pages: dict[str, httpx.Response | Exception | Handler] = {
            "/robots.txt": httpx.Response(200, text="User-agent: *\nDisallow: /admin\n")
        }
        self.requests: list[httpx.Request] = []
        self.times: list[float] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        self.times.append(self.clock.monotonic())
        answer = self.pages.get(request.url.path, httpx.Response(404))
        if isinstance(answer, Exception):
            raise answer
        response = answer if isinstance(answer, httpx.Response) else answer(request)
        try:
            content = response.content
        except httpx.ResponseNotRead:
            return response  # The test made its own stream.
        # A real response comes as a stream, and can be read only once.
        return httpx.Response(
            response.status_code, headers=response.headers, stream=httpx.ByteStream(content)
        )

    def paths(self) -> list[str]:
        return [request.url.path for request in self.requests]


class ListPublisher:
    def __init__(self) -> None:
        self.articles: list[Article] = []
        self.reports: list[CheckReport] = []
        self.error: Exception | None = None

    def publish(self, article: Article) -> None:
        if self.error:
            raise self.error
        self.articles.append(article)

    def report(self, report: CheckReport) -> None:
        self.reports.append(report)


def approved(name: str) -> Source:
    """A copy for tests. The real entry does not change."""
    return replace(SOURCES[name], approved=True)


def fixture(source: str, name: str) -> bytes:
    return (FIXTURES / source / f"{name}.html").read_bytes()


@pytest.fixture
def clock() -> FakeClock:
    return FakeClock()


@pytest.fixture
def website(clock: FakeClock) -> FakeWebsite:
    return FakeWebsite(clock)


@pytest.fixture
def fetcher(website: FakeWebsite, clock: FakeClock) -> Fetcher:
    return Fetcher(approved("abola"), httpx.Client(transport=httpx.MockTransport(website)), clock)
