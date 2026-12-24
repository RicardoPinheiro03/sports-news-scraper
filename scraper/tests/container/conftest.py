"""Runs the Docker image against a fake website. The tests do not build the image."""

import os
import shutil
import subprocess
import tempfile
import time
import uuid
from collections.abc import Callable, Iterator
from concurrent.futures import Future, ThreadPoolExecutor
from dataclasses import dataclass
from pathlib import Path

import pytest

IMAGE = os.environ.get("SPORTS_NEWS_IMAGE", "sports-news-scraper")
FAKE_WEBSITE = Path(__file__).parent / "fake_website.py"
HARDENING = (
    "--read-only",
    "--cap-drop=ALL",
    "--security-opt=no-new-privileges",
    "--memory=128m",
)
TWO_CLUBS = """[abola]
benfica = "https://www.abola.pt/futebol/benfica-450"
porto = "https://www.abola.pt/futebol/fc-porto-451"
"""
ONE_CLUB = """[abola]
porto = "https://www.abola.pt/futebol/fc-porto-451"
"""
# The check runs through this code, so that the process can tell its own peak memory.
CHECK = """
import resource, sys
from sports_news.cli import main
code = main(["check", "abola"])
print("peak_kib", resource.getrusage(resource.RUSAGE_SELF).ru_maxrss, file=sys.stderr)
sys.exit(code)
"""


def docker(*args: str, check: bool = True, timeout: float = 60) -> subprocess.CompletedProcess[str]:
    done = subprocess.run(
        ["docker", *args], capture_output=True, encoding="utf-8", timeout=timeout, check=False
    )
    if check and done.returncode:
        pytest.fail(f"docker {' '.join(args)} failed ({done.returncode}):\n{done.stderr}")
    return done


def wait_for_line(container: str, text: str, seconds: float) -> None:
    end = time.monotonic() + seconds
    while True:
        logs = docker("logs", container)
        output = logs.stdout + logs.stderr
        if text in output:
            return
        state = docker("inspect", "--format={{.State.Running}}", container).stdout.strip()
        if state != "true" or time.monotonic() > end:
            pytest.fail(f"{container} did not write {text!r}:\n{output}")
        time.sleep(0.2)


@pytest.fixture(scope="session")
def image() -> str:
    if not shutil.which("docker"):
        pytest.fail("the container tests need Docker, and there is no docker command")
    if docker("image", "inspect", IMAGE, check=False).returncode:
        pytest.fail(
            f"can't use the image {IMAGE!r}. Build it first (docker build -t {IMAGE} scraper), "
            "or name another one in SPORTS_NEWS_IMAGE. Also check that Docker runs."
        )
    return IMAGE


class Lab:
    """Makes the networks, containers and files of the tests, and removes them at the end."""

    def __init__(self, image: str, folder: Path) -> None:
        self.image = image
        self.folder = folder
        self.prefix = f"ctest-{uuid.uuid4().hex[:8]}"
        self.containers: list[str] = []
        self.networks: list[str] = []

    def make_certificate(self) -> None:
        if not shutil.which("openssl"):
            pytest.fail("the container tests need the openssl command")
        subprocess.run(
            ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
             "-subj", "/CN=www.abola.pt", "-addext", "subjectAltName=DNS:www.abola.pt",
             "-keyout", str(self.folder / "key.pem"), "-out", str(self.folder / "cert.pem")],
            check=True,
            capture_output=True,
        )  # fmt: skip
        (self.folder / "cert.pem").chmod(0o644)

    def website(self, name: str) -> tuple[str, str]:
        """Start a fake website on its own network. Give the network and the container."""
        network = f"{self.prefix}-{name}-net"
        container = f"{self.prefix}-{name}-web"
        self.networks.append(network)
        docker("network", "create", "--internal", network)
        self.containers.append(container)
        docker(
            "run", "--detach", f"--name={container}", f"--network={network}",
            "--network-alias=www.abola.pt", "--user=0", "--entrypoint=python",
            f"--volume={self.folder}:/fake:ro", f"--volume={FAKE_WEBSITE}:/fake_website.py:ro",
            self.image, "/fake_website.py",
        )  # fmt: skip
        wait_for_line(container, "ready", 20)
        return network, container

    def scraper_options(self, name: str, network: str, club_map: str) -> list[str]:
        """The options of `docker run` for a scraper that sees only the fake website."""
        config = self.folder / f"{name}-config"
        config.mkdir()
        (config / "clubs.toml").write_text(club_map, "utf-8")
        config.chmod(0o755)  # The user in the container is not the owner of these files.
        (config / "clubs.toml").chmod(0o644)
        container = f"{self.prefix}-{name}"
        self.containers.append(container)
        # Docker can pass the proxy of the computer to containers. It must not be used here.
        no_proxy = [f"--env={key}=" for key in ("HTTPS_PROXY", "https_proxy", "ALL_PROXY")]
        return [
            f"--name={container}",
            f"--network={network}",
            *HARDENING,
            *no_proxy,
            f"--volume={config}:/config:ro",
            f"--volume={self.folder / 'cert.pem'}:/cert.pem:ro",
            "--env=SSL_CERT_FILE=/cert.pem",
        ]

    def remove(self) -> None:
        for container in self.containers:
            docker("rm", "--force", "--volumes", container, check=False)
        for network in self.networks:
            docker("network", "rm", network, check=False)


@dataclass
class Result:
    code: int
    output: str
    errors: str
    website: list[str]
    """The lines of the fake website."""


@dataclass
class Stopped:
    code: int
    seconds: float
    errors: str


def website_lines(container: str) -> list[str]:
    return docker("logs", container).stdout.splitlines()


def run_pages(lab: Lab) -> Result:
    network, web = lab.website("pages")
    options = lab.scraper_options("pages", network, TWO_CLUBS)
    done = docker("run", *options, lab.image, "pages", "abola", check=False, timeout=60)
    return Result(done.returncode, done.stdout, done.stderr, website_lines(web))


def run_check(lab: Lab) -> Result:
    network, web = lab.website("check")
    options = lab.scraper_options("check", network, TWO_CLUBS)
    done = docker(
        "run", *options, "--entrypoint=python", lab.image, "-c", CHECK, check=False, timeout=75
    )
    return Result(done.returncode, done.stdout, done.stderr, website_lines(web))


def run_and_stop(lab: Lab) -> Stopped:
    network, _ = lab.website("run")
    options = lab.scraper_options("run", network, ONE_CLUB)
    container = f"{lab.prefix}-run"
    docker("run", "--detach", *options, lab.image, "run", "abola")
    wait_for_line(container, "next check in", 60)
    start = time.monotonic()
    docker("stop", container)
    seconds = time.monotonic() - start
    code = docker("inspect", "--format={{.State.ExitCode}}", container).stdout
    return Stopped(int(code), seconds, docker("logs", container).stderr)


@dataclass
class Runs:
    pages: Future[Result]
    check: Future[Result]
    stop: Future[Stopped]


@pytest.fixture(scope="session")
def runs(image: str) -> Iterator[Runs]:
    """The scraper waits 5 real seconds between requests. So all containers run side by side."""
    with tempfile.TemporaryDirectory(prefix="ctest-") as name:
        folder = Path(name)
        folder.chmod(0o755)
        lab = Lab(image, folder)
        try:
            lab.make_certificate()
            with ThreadPoolExecutor(max_workers=3) as pool:

                def start[T](scenario: Callable[[Lab], T]) -> Future[T]:
                    return pool.submit(scenario, lab)

                yield Runs(start(run_pages), start(run_check), start(run_and_stop))
        finally:
            lab.remove()
