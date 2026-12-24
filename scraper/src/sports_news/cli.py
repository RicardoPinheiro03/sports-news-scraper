"""Command line."""

import argparse
import logging
import sys
from collections.abc import Sequence

import httpx

from sports_news.clock import SystemClock
from sports_news.errors import ScraperError
from sports_news.fetcher import MIN_PAUSE, Fetcher
from sports_news.publisher import JsonLinesPublisher
from sports_news.scraper import MIN_INTERVAL, Scraper
from sports_news.sources import SOURCES, get_source


def _parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="sports-news",
        description="Read the news of one club from one newspaper website. "
        "Articles go to the output as JSON lines, and logs go to the error output.",
    )
    parser.add_argument("command", choices=["check", "run"], help="check once, or run forever")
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


def main(argv: Sequence[str] | None = None) -> int:
    args = _parser().parse_args(argv)
    logging.basicConfig(
        stream=sys.stderr, level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s"
    )
    logging.getLogger("httpx").setLevel(logging.WARNING)
    clock = SystemClock()
    try:
        source = get_source(args.website)
        with httpx.Client() as client:
            scraper = Scraper(
                source,
                args.club,
                Fetcher(source, client, clock, args.pause),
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
