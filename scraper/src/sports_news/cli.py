"""Command line."""

import argparse
import io
import logging
import sys
from collections.abc import Sequence

import httpx

from sports_news.clock import SystemClock
from sports_news.errors import FetchError, ScraperError
from sports_news.fetcher import MIN_PAUSE, Fetcher
from sports_news.layout import describe_links, describe_text
from sports_news.parser import parse_club_page
from sports_news.publisher import JsonLinesPublisher
from sports_news.scraper import MIN_INTERVAL, Scraper
from sports_news.sources import SOURCES, Source, club_page, get_source


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="sports-news",
        description="Read the news of one club from one newspaper website. "
        "Articles go to the output as JSON lines, and logs go to the error output.",
    )
    parser.add_argument(
        "command",
        choices=["check", "run", "layout"],
        help="check once, run forever, or describe the pages",
    )
    parser.add_argument("website", choices=sorted(SOURCES))
    parser.add_argument("--club", default="benfica", help="default: %(default)s")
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


def _print_layout(source: Source, club: str, fetcher: Fetcher) -> None:
    """Describe the club page and its first two articles."""
    page = fetcher.get(club_page(source, club))
    if page is None:
        raise FetchError("the website answered 304 to a normal request")
    print(page.url, *describe_links(source, page), sep="\n")
    for url in list(parse_club_page(source, page))[:2]:
        if article := fetcher.get(url):
            print(url, *describe_text(source, article), sep="\n")


def main(argv: Sequence[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    logging.basicConfig(
        stream=sys.stderr, level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s"
    )
    logging.getLogger("httpx").setLevel(logging.WARNING)
    if isinstance(sys.stdout, io.TextIOWrapper):
        sys.stdout.reconfigure(encoding="utf-8")
    clock = SystemClock()
    try:
        source = get_source(args.website)
        with httpx.Client() as client:
            fetcher = Fetcher(source, client, clock, args.pause)
            if args.command == "layout":
                _print_layout(source, args.club, fetcher)
                return 0
            scraper = Scraper(
                source,
                args.club,
                fetcher,
                JsonLinesPublisher(sys.stdout),
                clock,
                args.interval,
            )
            if args.command == "run":
                scraper.run_forever()
            report, _ = scraper.check()
    except ScraperError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    except KeyboardInterrupt:
        return 130
    return 1 if report.error or report.failed else 0
