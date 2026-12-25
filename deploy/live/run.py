"""Runs all parts with real news, and prints what happened without any title or article text.

Usage: python live/run.py [--clubs benfica arouca] [--checks 2] [--minutes 60]
       python live/run.py --made-up      to try this script without a request to the internet
       python live/run.py --running      to describe the app that already runs in this folder

The last one only reads. The first one sends real requests to the newspapers. So run it only when
the owner wants it, and never while another computer reads the same websites.
"""

import argparse
import json
import os
import re
import sys
import tempfile
import time
import tomllib
import traceback
from collections import Counter
from collections.abc import Iterable, Iterator, Mapping, Sequence
from pathlib import Path
from typing import Any

from account import Account, sign_in_first_time
from app import APP_URL, DEPLOY, App, Reader
from pages import Text, describe
from playwright.sync_api import Browser, Page, sync_playwright
from storage import read_object

WEBSITES = ("abola", "record")
HOSTS = {"www.abola.pt", "abola.pt", "www.record.pt", "record.pt"}
CLUB_MAP = DEPLOY.parent / "scraper/config/clubs.toml"
NEWEST = 5
"""Checks of each website to show, when the app already runs for a long time."""
OPENED = 3
"""Articles of each website that the browser opens, on a phone and on a computer."""

ARTICLES = """
SELECT coalesce(json_agg(row_to_json(a)), '[]') FROM (
  SELECT a.id, a.title, a.status, a.is_premium, a.section, a.raw_text_key, a.clean_text_key,
         a.published_at, a.first_seen_at,
         (SELECT min(website) FROM article_links WHERE article_id = a.id) AS website,
         ARRAY(SELECT club_id FROM article_clubs WHERE article_id = a.id) AS clubs
  FROM articles a ORDER BY a.id) a
"""
CHECKS = """
SELECT coalesce(json_agg(row_to_json(c)), '[]') FROM (
  SELECT website, found, new, failed, error,
         round(extract(epoch FROM ended_at - started_at)) AS seconds
  FROM checks ORDER BY id) c
"""

Row = dict[str, Any]


class WrongTitleError(Exception):
    """The page of an article has another title than the list."""


class TooWideError(Exception):
    """The page is wider than the screen."""


class RunningApp(App):
    """The app that the owner started in this folder. Only look at it."""

    def __init__(self) -> None:
        self._environ = dict(os.environ)


class ProblemList(list[str]):
    """Everything that must be fixed."""

    def check(self, is_good: bool, text: str) -> None:
        if not is_good:
            self.append(text)


def write_clubs(clubs: Sequence[str], folder: Path) -> None:
    """The club map with only these clubs. Without names, it has all clubs."""
    full = tomllib.loads(CLUB_MAP.read_text("utf-8"))
    lines = []
    for website in WEBSITES:
        lines.append(f"[{website}]")
        for club in clubs or full[website]:
            if club not in full[website]:
                raise SystemExit(f"the club map of {website} has no {club!r}")
            lines.append(f"{club} = {json.dumps(full[website][club])}")
    folder.chmod(0o755)  # The scraper is another user.
    (folder / "clubs.toml").write_text("\n".join(lines) + "\n", "utf-8")


def hide(text: str) -> str:
    """The address of an article has its title. Keep only the website and the kind of page."""

    def kind(match: re.Match[str]) -> str:
        host, _, path = match[0].split(":", 1)[1].lstrip("/").partition("/")
        host = host if host in HOSTS else "(another website)"
        if path.rstrip(":;,") == "robots.txt":
            return f"{host}/robots.txt"
        return f"{host} ({'article' if re.search('noticias/|detalhe/', path) else 'other page'})"

    return re.sub(r"[\w+.-]+:/\S*", kind, text)


def count_logs(lines: Iterable[str]) -> Counter[str]:
    """How often each warning came. Only lines of our own apps in their own form."""
    found: Counter[str] = Counter()
    for line in lines:
        part, _, text = line.partition("|")
        name = part.strip().removesuffix("-1")
        if scraper := re.search(r"[\d-]+ [\d:,]+ (ERROR|WARNING) (.*)", text):
            if not scraper[2].startswith("check finished"):
                message = re.sub(r"\d+", "N", hide(scraper[2]))
                found[f"{name}: {scraper[1]} {message}"] += 1
        elif middleware := re.search(r'"level": ?"(ERROR|WARN)"', text):
            try:
                fields = json.loads(text)
            except ValueError:  # Docker cut a long line.
                fields = {"msg": "(unreadable line)"}
            found[f"{name}: {middleware[1]} {fields['msg']} {fields.get('reason', '')}"] += 1
        elif normalizer := re.search(r"website=(\w+) code=(\w+)", text):
            found[f"{name}: {normalizer[1]} {normalizer[2]}"] += 1
    return found


def describe_checks(checks: Iterable[Row], problems: ProblemList) -> Iterator[str]:
    by_website: dict[str, list[Row]] = {website: [] for website in WEBSITES}
    for check in checks:
        by_website[check["website"]].append(check)
    for website, rows in by_website.items():
        problems.check(bool(rows), f"{website}: no check has ended")
        for number, row in enumerate(rows, start=1):
            error = hide(row["error"]) if row["error"] else None
            yield (
                f"{website}, check {number}: {row['found']} found, {row['new']} new, "
                f"{row['failed']} failed, {row['seconds']} seconds, error: {error}"
            )
            problems.check(
                not row["failed"] and not error, f"{website}: check {number} had a failure"
            )


def describe_articles(articles: Iterable[Row], problems: ProblemList) -> Iterator[str]:
    by_website: dict[str, list[Row]] = {website: [] for website in WEBSITES}
    for article in articles:
        by_website[article["website"]].append(article)
    for website, rows in by_website.items():
        states = Counter(row["status"] for row in rows)
        kinds = Counter({True: "premium", False: "free"}.get(r["is_premium"], "?") for r in rows)
        clubs = Counter(club for row in rows for club in row["clubs"])
        titles = Counter(row["title"] for row in rows)
        yield f"{website}: {len(rows)} articles, {dict(states)}, {dict(kinds)}, clubs {dict(clubs)}"
        missing = {
            "publish time": sum(row["published_at"] is None for row in rows),
            "section": sum(row["section"] is None for row in rows),
        }
        yield f"{website}: without {missing}"
        repeated = sum(count - 1 for count in titles.values())
        strange = sum(
            bool(re.search(r"�|Ã[\u0080-\u00bf‰“‡š]|&\w+;|<| \| ", row["title"] or ""))
            for row in rows
        )
        yield f"{website}: {repeated} titles are there twice, {strange} titles look strange"
        problems.check(bool(rows), f"{website}: no article arrived")
        problems.check(set(states) <= {"clean"}, f"{website}: articles are not clean")
        problems.check(kinds["?"] == 0, f"{website}: not clear if some articles are free")
        problems.check(not missing["publish time"], f"{website}: articles without a time")
        problems.check(not repeated and not strange, f"{website}: look at the titles")
        free = [row for row in rows if row["is_premium"] is False]
        problems.check(
            all(row["clean_text_key"] for row in free), f"{website}: free articles without text"
        )


def wait_for_checks(app: App, checks: int, minutes: float) -> bool:
    """True when each website had this many checks, and every article of them is ready."""
    end = time.monotonic() + minutes * 60
    while time.monotonic() < end:
        rows = json.loads(app.sql(CHECKS))
        done = Counter(row["website"] for row in rows)
        states = Counter(row["status"] for row in json.loads(app.sql(ARTICLES)))
        print(f"  checks {dict(done)}, articles {dict(states)}", file=sys.stderr, flush=True)
        if all(done[website] >= checks for website in WEBSITES) and not states["raw"]:
            return True
        time.sleep(30)
    return False


def read_texts(app: App, settings: Mapping[str, str], articles: Iterable[Row]) -> list[Text]:
    names = app.compose("ps", "--quiet", "garage").split()
    address = app.run(
        "docker",
        "inspect",
        "-f",
        "{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}",
        *names,
    ).strip()

    def read(key: str) -> str:
        return read_object(
            f"http://{address}:3900/articles/{key}",
            settings["STORAGE_READ_KEY"],
            settings["STORAGE_READ_SECRET"],
        ).decode()

    return [
        Text(read(row["raw_text_key"]), json.loads(read(row["clean_text_key"]))["blocks"])
        for row in articles
        if row["raw_text_key"] and row["clean_text_key"]
    ]


def look_as_user(
    app: App, browser: Browser, articles: list[Row], problems: ProblemList
) -> Iterator[str]:
    """Sign in, and compare what the app shows with the database."""
    context = browser.new_context(locale="pt-PT", timezone_id="Europe/Lisbon")
    context.set_default_timeout(20_000)
    page = context.new_page()
    sign_in_first_time(page, Account("leitor", app.add_user("leitor")))
    reader = Reader(context)

    shown: dict[int, Row] = {}
    cursor = ""
    while True:
        answer = reader.get(f"/api/v1/articles?limit=100{cursor}")
        shown |= {int(article["id"]): article for article in answer["articles"]}
        if not answer["nextCursor"]:
            break
        cursor = f"&cursor={answer['nextCursor']}"
    expected = {row["id"] for row in articles if row["title"]}
    yield f"the app lists {len(shown)} articles, the database has {len(expected)}"
    # New articles can arrive while we look.
    problems.check(expected <= set(shown), "the app does not list all articles")
    for site in reader.get("/api/v1/websites")["websites"]:
        yield f"the app says about {site['id']}: ok is {site['ok']}"
        problems.check(site["ok"], f"the app says that {site['id']} is not ok")

    errors: list[str] = []
    page.on("console", lambda m: errors.append("console") if m.type == "error" else None)
    page.on("pageerror", lambda _: errors.append("page"))
    first_page = {int(article["id"]) for article in reader.get("/api/v1/articles")["articles"]}
    opened = 0
    for website in WEBSITES:
        ids = [
            row["id"]
            for row in articles
            if row["website"] == website and row["clean_text_key"] and row["id"] in shown
        ]
        for number in sorted(ids, key=lambda number: number not in first_page)[:OPENED]:
            for width in (390, 1280):
                try:
                    open_article(page, shown[number], width, number in first_page)
                    opened += 1
                except Exception as error:
                    place = f"{website}: an article on a screen of {width}"
                    problems.append(f"{place}: {safe_error(error)}")
    yield f"opened {opened} pages in the browser, {len(errors)} errors: {dict(Counter(errors))}"
    problems.check(not errors, "the browser reported errors")
    context.close()


def open_article(page: Page, article: Row, width: int, is_on_first_page: bool) -> None:
    page.set_viewport_size({"width": width, "height": 844})
    if is_on_first_page:
        page.goto(APP_URL)
        page.get_by_role("link", name=article["title"]).first.click()
    else:
        page.goto(f"{APP_URL}/artigo/{article['id']}")
    heading = page.get_by_role("heading", level=1)
    heading.wait_for()
    if heading.inner_text().split() != article["title"].split():
        raise WrongTitleError
    if page.evaluate("document.documentElement.scrollWidth > document.documentElement.clientWidth"):
        raise TooWideError


def read_settings(env_file: Path) -> dict[str, str]:
    lines = env_file.read_text("utf-8").splitlines()
    return dict(line.split("=", 1) for line in lines if re.match(r"[A-Z_]+=", line))


def describe_news(
    app: App, settings: Mapping[str, str], checks: list[Row], problems: ProblemList
) -> list[Row]:
    articles: list[Row] = json.loads(app.sql(ARTICLES))
    _print("Checks", describe_checks(checks, problems))
    _print("Articles", describe_articles(articles, problems))
    for website in WEBSITES:
        own = [row for row in articles if row["website"] == website]
        _print(f"Text of {website}", describe(read_texts(app, settings, own)))
    return articles


def print_logs(app: App, scrapers: Iterable[str]) -> None:
    logs = app.compose("logs", "--no-color", *scrapers, "middleware", "normalizer")
    counted = count_logs(logs.splitlines()).most_common(40)
    _print("Logs", (f"{count:5} {text}" for text, count in counted))


def look_at_running_app(app: App, settings: Mapping[str, str], problems: ProblemList) -> None:
    """It starts, stops and changes nothing."""
    checks = json.loads(app.sql(CHECKS))
    newest = [
        row
        for website in WEBSITES
        for row in [check for check in checks if check["website"] == website][-NEWEST:]
    ]
    describe_news(app, settings, newest, problems)
    print_logs(app, WEBSITES)


def run(
    clubs: Sequence[str], checks: int, minutes: float, made_up: bool, problems: ProblemList
) -> None:
    with tempfile.TemporaryDirectory() as name:
        folder = Path(name)
        club_folder = folder / "clubs"
        club_folder.mkdir()
        write_clubs(clubs, club_folder)
        app = App(
            folder,
            COMPOSE_PROJECT_NAME="sports-news-live",
            COMPOSE_PROFILES="demo" if made_up else "live",
            COMPOSE_FILE=os.pathsep.join(["compose.yaml", "live/compose.yaml"]),
            LIVE_CLUBS=str(club_folder),
        )
        settings = read_settings(folder / "env")
        scrapers = [f"{website}-demo" if made_up else website for website in WEBSITES]
        app.remove()
        try:
            app.start()
            problems.check(
                wait_for_checks(app, checks, minutes), f"not ready after {minutes} minutes"
            )
            # Now nothing changes while we look, and the newspapers get no more requests.
            for scraper in scrapers:
                app.stop_part(scraper)
            articles = describe_news(app, settings, json.loads(app.sql(CHECKS)), problems)
            with sync_playwright() as playwright:
                browser = playwright.chromium.launch(executable_path=os.environ.get("E2E_BROWSER"))
                _print("App", look_as_user(app, browser, articles, problems))
                browser.close()
        finally:
            try:
                print_logs(app, scrapers)
            except Exception as error:  # Do not hide the first error.
                problems.append(f"no logs: {safe_error(error)}")
            finally:
                app.remove()  # Always, because a live scraper would go on forever.


def _print(title: str, lines: Iterable[str]) -> None:
    print(f"\n{title}\n{'-' * len(title)}", flush=True)
    for line in lines:
        print(line, flush=True)


def safe_error(error: BaseException) -> str:
    """The type and the places in our code. The message could have a title."""
    places = [
        f"{Path(frame.filename).name}:{frame.lineno}"
        for frame in traceback.extract_tb(error.__traceback__)
        if DEPLOY in Path(frame.filename).parents and ".venv" not in frame.filename
    ]
    return f"{type(error).__name__} at {' < '.join(reversed(places))}"


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Run all parts with real news.")
    parser.add_argument("--clubs", nargs="*", default=[], help="default: all clubs")
    parser.add_argument("--checks", type=int, default=2, help="checks of each website")
    parser.add_argument("--minutes", type=float, default=60, help="the longest time to wait")
    kind = parser.add_mutually_exclusive_group()
    kind.add_argument("--running", action="store_true", help="only look at the app that runs")
    kind.add_argument("--made-up", action="store_true", help="use the made-up news")
    args = parser.parse_args(argv)
    problems = ProblemList()
    stopped = 0
    try:
        if args.running:
            look_at_running_app(RunningApp(), read_settings(DEPLOY / ".env"), problems)
        else:
            run(args.clubs, args.checks, args.minutes, args.made_up, problems)
    except (Exception, KeyboardInterrupt) as error:
        # Python would print the message, and it could have a title.
        problems.append(f"the run stopped: {safe_error(error)}")
        stopped = 130 if isinstance(error, KeyboardInterrupt) else 2
    _print("Problems", problems or ["none"])
    return stopped or (1 if problems else 0)


if __name__ == "__main__":
    sys.exit(main())
