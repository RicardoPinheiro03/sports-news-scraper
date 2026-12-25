"""Starts the whole app in Docker, and does what a user or a newspaper would do."""

import json
import os
import subprocess
import time
from collections.abc import Callable
from pathlib import Path
from typing import Any

from playwright.sync_api import Browser, BrowserContext, Playwright

DEPLOY = Path(__file__).parents[1]
PROJECT = "sports-news-e2e"
APP_URL = "http://localhost:18080"
SIGN_IN_URL = "http://localhost:18180"
PUBLIC = ("--public", "news.test", "sign-in.test")
OPEN = ":compose.open.yaml"
SETTINGS = {"APP_PORT=8080": "APP_PORT=18080", "SIGN_IN_PORT=8180": "SIGN_IN_PORT=18180"}
# The public mode has its own port for the admin pages, because both apps run at the same time.
PUBLIC_SETTINGS = {"SIGN_IN_PORT=8180": "SIGN_IN_PORT=18280"}

# Runs in the image of the scraper, so the message takes the same way as real news.
PUBLISH = """
import os, sys
from sports_news.models import Article
from sports_news.rabbit import RabbitPublisher, connection_factory
publisher = RabbitPublisher(connection_factory(os.environ["SPORTS_NEWS_RABBITMQ_URL"]))
for line in sys.stdin:
    publisher.publish(Article.model_validate_json(line))
publisher.close()
"""


def wait_for[T](what: str, look: Callable[[], T | None], seconds: float = 60) -> T:
    """Ask again and again until there is an answer that is not empty."""
    end = time.monotonic() + seconds
    while True:
        if found := look():
            return found
        if time.monotonic() > end:
            raise AssertionError(f"waited {seconds:.0f} seconds for: {what}")
        time.sleep(0.5)


def open_browser(playwright: Playwright, *args: str) -> Browser:
    # E2E_BROWSER is the path of an installed Chromium. Without it, Playwright uses its own.
    return playwright.chromium.launch(executable_path=os.environ.get("E2E_BROWSER"), args=args)


def news(number: str, **changes: object) -> dict[str, Any]:
    """One made-up article, as the scraper sends it. The number makes it unique."""
    return {
        "newspaper": "A Bola",
        "website": "abola",
        "url": f"https://www.abola.pt/noticias/teste-{number}",
        "title_raw": f"Notícia de teste {number}",
        "tags": ["benfica"],
        "is_premium": False,
        "published_at": "2026-12-24T12:00:00Z",
        "seen_at": "2026-12-24T12:05:00Z",
        "content_raw": f"<p>Texto de teste {number}.</p>",
        **changes,
    }


class App:
    """Its own project, volumes and ports, so it does not touch an app that already runs."""

    def __init__(self, folder: Path, public: bool = False, **environ: str) -> None:
        """`environ` changes settings of Compose, for example COMPOSE_PROFILES."""
        env_file = folder / "env"
        mode = PUBLIC if public else ()
        subprocess.run([DEPLOY / "new-env.sh", *mode, env_file], check=True, capture_output=True)
        text = env_file.read_text("utf-8")
        settings = PUBLIC_SETTINGS if public else SETTINGS
        for old, new in settings.items():
            assert old in text
            text = text.replace(old, new)
        env_file.write_text(text, "utf-8")
        names = {line.split("=")[0] for line in text.splitlines()}
        # Settings of this computer must not change the test.
        self._environ = {
            key: value
            for key, value in os.environ.items()
            if key not in names and not key.startswith("COMPOSE_")
        }
        self._environ |= {"COMPOSE_PROJECT_NAME": PROJECT, "COMPOSE_ENV_FILES": str(env_file)}
        if public:
            files = "compose.yaml:compose.public.yaml:e2e/compose.public-test.yaml"
            self._environ |= {"COMPOSE_FILE": files, "COMPOSE_PROJECT_NAME": f"{PROJECT}-public"}
        self._environ |= environ

    def run(self, *command: str | Path, text: str | None = None, seconds: float = 120) -> str:
        done = subprocess.run(
            command,
            input=text,
            capture_output=True,
            encoding="utf-8",
            timeout=seconds,
            cwd=DEPLOY,
            env=self._environ,
            check=False,
        )
        assert done.returncode == 0, f"{command[:4]} failed:\n{done.stdout[-3000:]}{done.stderr}"
        return done.stdout

    def compose(self, *args: str, text: str | None = None, seconds: float = 120) -> str:
        return self.run("docker", "compose", *args, text=text, seconds=seconds)

    def start(self) -> None:
        self.compose("up", "--detach", "--wait", "--no-build", seconds=600)

    def remove(self) -> None:
        """Also the data. It belongs to the test only."""
        self.compose("down", "--volumes", "--remove-orphans", "--timeout", "5")

    def stop_part(self, name: str) -> None:
        self.compose("stop", name)

    def start_part(self, name: str) -> None:
        self.compose("up", "--detach", "--wait", "--no-build", "--no-deps", name, seconds=300)

    def open_news(self, everybody: bool) -> None:
        """Start the backend again with or without the file that opens the news."""
        files = self._environ["COMPOSE_FILE"].removesuffix(OPEN)
        self._environ["COMPOSE_FILE"] = files + OPEN * everybody
        self.start_part("backend")

    def in_scraper(self, code: str, text: str | None = None) -> str:
        """Run Python in a new container with the image and the network of a scraper."""
        return self.compose(
            "run", "--rm", "--no-deps", "-T", "--entrypoint", "python", "abola-demo", "-c", code,
            text=text,
        )  # fmt: skip

    def publish(self, *articles: dict[str, Any]) -> None:
        self.in_scraper(PUBLISH, "\n".join(json.dumps(article) for article in articles))

    def sql(self, query: str, user: str = "postgres", database: str = "news") -> str:
        """Ask the database directly. Only for things that no user can see."""
        return self.compose(
            "exec", "-T", "postgres", "psql", "-qAt", "-U", user, "-d", database, "-c", query
        ).strip()

    def add_user(self, name: str) -> str:
        """Give the first password."""
        return self.run(DEPLOY / "add-user.sh", name).split()[-1]


class Reader:
    """A user who is signed in, with a browser."""

    def __init__(self, context: BrowserContext) -> None:
        self.context = context

    def status(self, path: str) -> int:
        return self.context.request.get(APP_URL + path).status

    def get(self, path: str) -> Any:  # noqa: ANN401 - JSON
        answer = self.context.request.get(APP_URL + path)
        assert answer.status == 200, f"{path} answered {answer.status}: {answer.text()}"
        return answer.json()

    def articles(self, query: str = "") -> list[dict[str, Any]]:
        found: list[dict[str, Any]] = self.get(f"/api/v1/articles?limit=100&{query}")["articles"]
        return found

    def titled(self, title: str) -> list[dict[str, Any]]:
        return [article for article in self.articles() if article["title"] == title]

    def wait_for_title(self, title: str, seconds: float = 60) -> dict[str, Any]:
        def look() -> list[dict[str, Any]]:
            answer = self.context.request.get(f"{APP_URL}/api/v1/articles?limit=100")
            if answer.status != 200:
                return []
            return [a for a in answer.json()["articles"] if a["title"] == title]

        return wait_for(f"the article {title!r}", look, seconds)[0]
