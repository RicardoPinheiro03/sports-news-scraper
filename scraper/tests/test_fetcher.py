import gzip
from collections.abc import Iterator

import httpx
import pytest

from sports_news import fetcher as module
from sports_news.errors import (
    BlockedError,
    FetchError,
    ForbiddenUrlError,
    RateLimitedError,
    RobotsError,
    SourceNotApprovedError,
    TemporaryError,
)
from sports_news.fetcher import Fetcher
from sports_news.sources import SOURCES
from tests.conftest import FakeClock, FakeWebsite, approved

URL = "https://www.abola.pt/a"


def test_refuses_a_website_that_is_not_approved(clock: FakeClock) -> None:
    source = module.Source(**{**vars(SOURCES["abola"]), "approved": False})
    with pytest.raises(SourceNotApprovedError):
        Fetcher(source, httpx.Client(), clock)


def test_reads_robots_first_and_waits_between_requests(
    fetcher: Fetcher, website: FakeWebsite
) -> None:
    website.pages["/a"] = httpx.Response(200, text="olá")
    page = fetcher.get(URL)
    fetcher.get(URL)
    assert page is not None and page.body.decode() == "olá"
    assert website.paths() == ["/robots.txt", "/a", "/a"]
    assert website.times == [0, 5, 10]
    assert "sports-news-scraper" in website.requests[0].headers["User-Agent"]


def test_obeys_a_longer_crawl_delay(fetcher: Fetcher, website: FakeWebsite) -> None:
    website.pages["/robots.txt"] = httpx.Response(200, text="User-agent: *\nCrawl-delay: 20")
    website.pages["/a"] = httpx.Response(200)
    fetcher.get(URL)
    assert website.times == [0, 20]


@pytest.mark.parametrize(
    "url",
    [
        "http://www.abola.pt/a",
        "https://example.com/a",
        "https://www.abola.pt.example.com/a",
        "https://user@www.abola.pt/a",
        "https://www.abola.pt:8443/a",
    ],
)
def test_refuses_other_addresses_also_after_a_redirect(
    fetcher: Fetcher, website: FakeWebsite, url: str
) -> None:
    with pytest.raises(ForbiddenUrlError):
        fetcher.get(url)
    assert website.requests == []
    website.pages["/a"] = httpx.Response(302, headers={"Location": url})
    with pytest.raises(ForbiddenUrlError):
        fetcher.get(URL)
    assert website.paths() == ["/robots.txt", "/a"]


def test_obeys_robots(fetcher: Fetcher, website: FakeWebsite) -> None:
    with pytest.raises(ForbiddenUrlError):
        fetcher.get("https://www.abola.pt/admin/x")
    assert website.paths() == ["/robots.txt"]


def test_reads_no_page_when_robots_fails(fetcher: Fetcher, website: FakeWebsite) -> None:
    website.pages["/robots.txt"] = httpx.Response(500)
    with pytest.raises(FetchError):
        fetcher.get(URL)
    assert set(website.paths()) == {"/robots.txt"}


HTML = "<!DOCTYPE html><html><body>User-agent: *</body></html>"


@pytest.mark.parametrize(
    "answer",
    [
        httpx.Response(400),
        httpx.Response(302, headers={"Location": "/robots.txt"}),
        httpx.Response(302, headers={"Location": "https://example.com/robots.txt"}),
        httpx.Response(200, headers={"Content-Encoding": "br"}),
        httpx.Response(200, html=HTML),
        httpx.Response(200, text="\ufeff\n" + HTML),
        httpx.Response(200, html="Bem-vindo"),
    ],
    ids=["status", "redirects", "other host", "encoding", "html", "html as text", "no tags"],
)
def test_reads_no_page_when_robots_is_unreadable(
    fetcher: Fetcher, website: FakeWebsite, answer: httpx.Response
) -> None:
    website.pages["/robots.txt"] = answer
    website.pages["/a"] = httpx.Response(200)
    with pytest.raises(RobotsError):
        fetcher.get(URL)
    assert set(website.paths()) == {"/robots.txt"}


@pytest.mark.parametrize(
    ("status", "error"),
    [(403, BlockedError), (429, RateLimitedError), (503, TemporaryError)],
)
def test_robots_keeps_the_errors_that_have_their_own_rule(
    fetcher: Fetcher, website: FakeWebsite, status: int, error: type[FetchError]
) -> None:
    website.pages["/robots.txt"] = httpx.Response(status)
    with pytest.raises(error):
        fetcher.get(URL)


def test_robots_rules_with_the_type_html_are_used(fetcher: Fetcher, website: FakeWebsite) -> None:
    website.pages["/robots.txt"] = httpx.Response(200, html="User-agent: *\nDisallow: /admin\n")
    website.pages["/a"] = httpx.Response(200)
    assert fetcher.get(URL) is not None
    with pytest.raises(ForbiddenUrlError):
        fetcher.get("https://www.abola.pt/admin")


@pytest.mark.parametrize(
    ("start", "end"), [("www.abola.pt", "abola.pt"), ("abola.pt", "www.abola.pt")]
)
def test_follows_a_redirect_between_the_two_hosts(
    fetcher: Fetcher, website: FakeWebsite, start: str, end: str
) -> None:
    def page(request: httpx.Request) -> httpx.Response:
        if request.url.host == start:
            return httpx.Response(301, headers={"Location": f"https://{end}/a"})
        return httpx.Response(200)

    website.pages["/a"] = page
    found = fetcher.get(f"https://{start}/a")
    assert found is not None and found.url == f"https://{end}/a"


@pytest.mark.parametrize("problem", [httpx.Response(503), httpx.ReadTimeout("slow")])
def test_tries_again_three_times_and_waits_longer(
    fetcher: Fetcher, website: FakeWebsite, problem: httpx.Response | Exception
) -> None:
    website.pages["/a"] = problem
    with pytest.raises(TemporaryError):
        fetcher.get(URL)
    assert website.paths().count("/a") == 4
    assert website.times[1:] == [5, 15, 35, 75]


@pytest.mark.parametrize("status", [401, 403])
def test_does_not_insist_when_blocked(fetcher: Fetcher, website: FakeWebsite, status: int) -> None:
    website.pages["/a"] = httpx.Response(status)
    with pytest.raises(BlockedError):
        fetcher.get(URL)
    assert website.paths().count("/a") == 1


@pytest.mark.parametrize(
    ("header", "seconds"),
    [
        ("120", 120),
        ("9" * 400, 7 * 24 * 3600),
        ("Wed, 01 Jul 2026 12:10:00 GMT", 595),
        ("", None),
        ("soon", None),
    ],
)
def test_too_many_requests(
    fetcher: Fetcher, website: FakeWebsite, header: str, seconds: float | None
) -> None:
    website.pages["/a"] = httpx.Response(429, headers={"Retry-After": header})
    with pytest.raises(RateLimitedError) as caught:
        fetcher.get(URL)
    assert caught.value.retry_after == seconds


def test_asks_for_changes_only(fetcher: Fetcher, website: FakeWebsite) -> None:
    def page(request: httpx.Request) -> httpx.Response:
        if request.headers.get("If-None-Match") == '"1"':
            return httpx.Response(304)
        return httpx.Response(200, headers={"ETag": '"1"'})

    website.pages["/a"] = page
    first = fetcher.get(URL)
    assert first is not None
    assert fetcher.get(URL, first.validators) is None


def test_refuses_a_very_large_page(
    fetcher: Fetcher, website: FakeWebsite, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(module, "MAX_BYTES", 10)
    website.pages["/robots.txt"] = httpx.Response(404)
    website.pages["/a"] = httpx.Response(200, text="x" * 11)
    with pytest.raises(FetchError, match="larger"):
        fetcher.get(URL)


def test_pause_is_never_shorter_than_the_rule(website: FakeWebsite, clock: FakeClock) -> None:
    client = httpx.Client(transport=httpx.MockTransport(website))
    website.pages["/a"] = httpx.Response(200)
    Fetcher(approved("abola"), client, clock, pause=0).get(URL)
    assert website.times == [0, 5]


def packed(body: bytes, encoding: str = "gzip") -> httpx.Response:
    return httpx.Response(
        200, headers={"Content-Encoding": encoding}, stream=httpx.ByteStream(body)
    )


def test_robots_sees_the_address_that_is_sent(fetcher: Fetcher, website: FakeWebsite) -> None:
    for path in ("/x/../admin/1", "/%61dmin/1", "/x/%2e%2e/admin/1"):
        with pytest.raises(ForbiddenUrlError):
            fetcher.get(f"https://www.abola.pt{path}")
    assert website.paths() == ["/robots.txt"]


def test_reads_a_packed_page(fetcher: Fetcher, website: FakeWebsite) -> None:
    website.pages["/a"] = lambda _: packed(gzip.compress(b"ol") + gzip.compress("á".encode()))
    page = fetcher.get(URL)
    assert page is not None and page.body.decode() == "olá"
    assert website.requests[-1].headers["Accept-Encoding"] == "gzip"


@pytest.mark.parametrize(
    "answer",
    [
        packed(b"broken"),
        packed(gzip.compress(gzip.compress(b"x")), "gzip, gzip"),
        packed(gzip.compress(b"x" * (module.MAX_BYTES + 1))),
        httpx.Response(302, headers={"Location": "https://[bad"}),
    ],
)
def test_refuses_a_broken_answer(
    fetcher: Fetcher, website: FakeWebsite, answer: httpx.Response
) -> None:
    website.pages["/a"] = lambda _: answer
    with pytest.raises(FetchError):
        fetcher.get(URL)


def test_an_incomplete_page_is_tried_again(fetcher: Fetcher, website: FakeWebsite) -> None:
    website.pages["/a"] = lambda _: packed(gzip.compress(b"x" * 1000)[:-12])
    with pytest.raises(TemporaryError):
        fetcher.get(URL)


def test_a_block_with_a_broken_body_is_still_a_block(
    fetcher: Fetcher, website: FakeWebsite
) -> None:
    class Broken(httpx.SyncByteStream):
        def __iter__(self) -> Iterator[bytes]:
            raise httpx.ReadTimeout("slow")

    website.pages["/a"] = lambda _: httpx.Response(403, stream=Broken())
    with pytest.raises(BlockedError):
        fetcher.get(URL)
    assert website.paths().count("/a") == 1


def test_a_challenge_page_is_a_block(fetcher: Fetcher, website: FakeWebsite) -> None:
    website.pages["/a"] = httpx.Response(200, headers={"cf-mitigated": "challenge"})
    with pytest.raises(BlockedError):
        fetcher.get(URL)


def test_the_pause_starts_when_the_answer_ends(
    fetcher: Fetcher, website: FakeWebsite, clock: FakeClock
) -> None:
    def slow(_: httpx.Request) -> httpx.Response:
        clock.passed += 6
        return httpx.Response(200)

    website.pages["/a"] = slow
    fetcher.get(URL)
    fetcher.get(URL)
    assert website.times == [0, 5, 16]


@pytest.mark.parametrize("charset", ["utf-8-sig", "nonsense"])
def test_unknown_encoding(fetcher: Fetcher, website: FakeWebsite, charset: str) -> None:
    website.pages["/a"] = httpx.Response(
        200, headers={"Content-Type": f"text/html; charset={charset}"}, content="olá".encode()
    )
    page = fetcher.get(URL)
    assert page is not None and page.charset == "utf-8"
