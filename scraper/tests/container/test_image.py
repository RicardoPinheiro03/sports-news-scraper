"""Tests of the Docker image. Run them with `uv run pytest -m container`."""

import json

import pytest

from tests.container.conftest import Runs, docker
from tests.container.fake_website import BOTH_CLUBS, ONE_CLUB, TITLES

pytestmark = pytest.mark.container

SITE = "https://www.abola.pt"


def test_pages_counts_the_articles_of_a_mounted_club_map(runs: Runs) -> None:
    result = runs.pages.result()
    assert result.code == 0, result.errors
    assert result.output.splitlines() == ["latest news: 2", "benfica: 2", "porto: 1"]


def test_check_writes_one_line_per_article_with_all_its_tags(runs: Runs) -> None:
    result = runs.check.result()
    assert result.code == 0, result.errors
    articles = [json.loads(line) for line in result.output.splitlines()]
    assert len(articles) == 2
    assert {a["url"]: (a["title_raw"], a["tags"]) for a in articles} == {
        SITE + BOTH_CLUBS: (TITLES[BOTH_CLUBS], ["benfica", "porto"]),
        SITE + ONE_CLUB: (TITLES[ONE_CLUB], ["benfica"]),
    }


def test_all_requests_of_a_check_use_one_connection(runs: Runs) -> None:
    lines = runs.check.result().website
    # robots.txt, the latest news, two club pages and two articles.
    assert sum(line.startswith("request ") for line in lines) == 6, lines
    assert lines.count("connection") == 1, lines


def test_peak_memory_of_a_check_is_under_100_mb(runs: Runs) -> None:
    errors = runs.check.result().errors
    peaks = [int(line.split()[1]) for line in errors.splitlines() if line.startswith("peak_kib ")]
    assert len(peaks) == 1, errors
    assert peaks[0] < 100 * 1024


def test_run_stops_fast_after_docker_stop(runs: Runs) -> None:
    result = runs.stop.result()
    assert result.code == 0, result.errors
    assert result.seconds < 3


def test_container_does_not_run_as_root(image: str) -> None:
    user = docker("run", "--rm", "--network=none", "--entrypoint=id", image, "-u").stdout
    assert int(user) != 0


def test_unpacked_image_is_smaller_than_200_mb(image: str) -> None:
    # `docker image inspect` gives another size with each storage driver.
    output = docker(
        "run", "--rm", "--network=none", "--user=0", "--entrypoint=du", image, "-sxm", "/"
    ).stdout
    assert int(output.split()[0]) < 200
