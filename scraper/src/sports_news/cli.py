"""Command line."""

import argparse
import io
import logging
import os
import signal
import sys
from collections.abc import Iterator, Sequence
from contextlib import contextmanager
from pathlib import Path
from types import FrameType

from sports_news.clock import Clock, SystemClock
from sports_news.clubs import ClubMap
from sports_news.errors import ClubMapError, FetchError, ScraperError
from sports_news.fetcher import MIN_PAUSE, Fetcher, new_client
from sports_news.health import HealthClock, HealthFile, health_path
from sports_news.layout import describe_links, describe_text
from sports_news.parser import parse_list
from sports_news.publisher import JsonLinesPublisher, Publisher
from sports_news.rabbit import RabbitPublisher, connection_factory
from sports_news.scraper import MIN_INTERVAL, Scraper
from sports_news.sources import SOURCES, Source, get_source


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="sports-news",
        description="Read the news of the clubs in the club map from one newspaper website. "
        "Articles go to the output as JSON lines, and logs go to the error output. "
        "When SPORTS_NEWS_RABBITMQ_URL is set, check and run send to RabbitMQ instead.",
    )
    parser.add_argument(
        "command",
        choices=["check", "run", "pages", "layout"],
        help="check once, run forever, count the articles on each club page, or describe the pages",
    )
    parser.add_argument("website", choices=sorted(SOURCES))
    parser.add_argument(
        "--clubs",
        type=Path,
        default=Path(os.environ.get("SPORTS_NEWS_CLUBS", "config/clubs.toml")),
        help="the club map file, default: %(default)s",
    )
    parser.add_argument(
        "--club", help="with layout: describe the page of this club, not the latest news"
    )
    parser.add_argument(
        "--interval",
        type=float,
        default=MIN_INTERVAL,
        help="seconds between two checks, at least %(default)s",
    )
    parser.add_argument(
        "--pause",
        type=float,
        default=MIN_PAUSE,
        help="seconds between two requests, at least %(default)s",
    )
    return parser


@contextmanager
def _publisher(command: str) -> Iterator[Publisher]:
    """The address has a password, so it comes from the environment, not from an option."""
    url = os.environ.get("SPORTS_NEWS_RABBITMQ_URL")
    if not url or command not in ("check", "run"):
        yield JsonLinesPublisher(sys.stdout)
        return
    publisher = RabbitPublisher(connection_factory(url))
    try:
        yield publisher
    finally:
        publisher.close()


def _print_layout(source: Source, url: str, fetcher: Fetcher) -> None:
    """Describe a page with news and its first two articles."""
    page = fetcher.get(url)
    if page is None:
        raise FetchError("the website answered 304 to a normal request")
    print(page.url, *describe_links(source, page), sep="\n")
    for url in list(parse_list(source, page))[:2]:
        if article := fetcher.get(url):
            print(url, *describe_text(source, article), sep="\n")


def _print_pages(scraper: Scraper) -> int:
    """Test the club map. The result is 1 when a page has a problem."""
    problems = 0
    for name, result in scraper.list_pages():
        problems += isinstance(result, str)
        print(f"{name}: {result}", flush=True)
    return 1 if problems else 0


def _stop(signum: int, frame: FrameType | None) -> None:
    raise SystemExit(0)


def main(argv: Sequence[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    logging.basicConfig(
        stream=sys.stderr, level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s"
    )
    logging.getLogger("httpx").setLevel(logging.WARNING)
    # Its messages can name the user of RabbitMQ. Our errors say what happened.
    logging.getLogger("pika").setLevel(logging.CRITICAL)
    if isinstance(sys.stdout, io.TextIOWrapper):
        sys.stdout.reconfigure(encoding="utf-8")
    # Python ignores this signal as the first process of a container. Docker then waits 10 seconds.
    signal.signal(signal.SIGTERM, _stop)
    clock: Clock = SystemClock()
    if args.command == "run":
        health = HealthFile(health_path(os.environ), clock)
        health.beat(0)
        clock = HealthClock(clock, health)
    try:
        source = get_source(args.website)
        club_map = ClubMap(args.clubs, source)
        clubs = club_map.read()  # Show a mistake in the file now, not after the first check.
        with _publisher(args.command) as publisher, new_client() as client:
            fetcher = Fetcher(source, client, clock, args.pause)
            if args.command == "layout":
                if args.club and args.club not in clubs:
                    raise ClubMapError(f"{args.club} is not in the club map")
                _print_layout(source, clubs.get(args.club, source.latest), fetcher)
                return 0
            scraper = Scraper(source, club_map.read, fetcher, publisher, clock, args.interval)
            if args.command == "pages":
                return _print_pages(scraper)
            if args.command == "run":
                scraper.run_forever()
            report, _ = scraper.check()
    except ScraperError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        return 130
    return 1 if report.error or report.failed else 0
