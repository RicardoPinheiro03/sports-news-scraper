import logging
from pathlib import Path

import pytest

from sports_news.clock import SystemClock
from sports_news.health import (
    DEFAULT_PATH,
    GRACE,
    PATH_VARIABLE,
    HealthClock,
    HealthFile,
    health_path,
    main,
)
from tests.conftest import FakeClock


@pytest.fixture
def path(tmp_path: Path) -> Path:
    return tmp_path / "health"


@pytest.mark.parametrize("wait", [0.0, 5.0, 24 * 3600.0, 7 * 24 * 3600.0])
def test_healthy_until_the_wait_and_the_grace_time_have_passed(
    path: Path, clock: FakeClock, wait: float
) -> None:
    health = HealthFile(path, clock)
    health.beat(wait)
    clock.sleep(wait + GRACE)
    assert health.is_healthy()
    clock.sleep(1)
    assert not health.is_healthy()


def test_a_new_beat_replaces_the_old_one(path: Path, clock: FakeClock) -> None:
    health = HealthFile(path, clock)
    health.beat(3600)
    health.beat(5)
    clock.sleep(5 + GRACE + 1)
    assert not health.is_healthy()
    health.beat(5)
    assert health.is_healthy()
    assert list(path.parent.iterdir()) == [path]  # No temporary file stays.


def test_another_process_reads_the_same_file(path: Path, clock: FakeClock) -> None:
    HealthFile(path, clock).beat(5)
    assert HealthFile(path, clock).is_healthy()


def test_missing_file_is_unhealthy(path: Path, clock: FakeClock) -> None:
    assert not HealthFile(path, clock).is_healthy()


@pytest.mark.parametrize(
    "content", [b"", b"fine", b"2999-01-01T00:00:00", b"\xff\xfe", b"2999-01-0"]
)
def test_broken_file_is_unhealthy(path: Path, clock: FakeClock, content: bytes) -> None:
    path.write_bytes(content)
    assert not HealthFile(path, clock).is_healthy()


def test_folder_in_place_of_the_file_does_not_stop_the_scraper(
    path: Path, clock: FakeClock, caplog: pytest.LogCaptureFixture
) -> None:
    path.mkdir()
    health = HealthFile(path, clock)
    with caplog.at_level(logging.WARNING):
        health.beat(5)
    assert "can't write the health file" in caplog.text
    assert not health.is_healthy()
    assert list(path.parent.iterdir()) == [path]


def test_missing_folder_does_not_stop_the_scraper(tmp_path: Path, clock: FakeClock) -> None:
    health = HealthFile(tmp_path / "missing" / "health", clock)
    health.beat(5)
    assert not health.is_healthy()


@pytest.mark.parametrize("wait", [float("inf"), float("nan"), 1e30])
def test_impossible_wait_does_not_stop_the_scraper(
    path: Path, clock: FakeClock, wait: float
) -> None:
    HealthFile(path, clock).beat(wait)
    assert not path.exists()


@pytest.mark.parametrize(
    ("environ", "expected"),
    [
        ({}, DEFAULT_PATH),
        ({"SPORTS_NEWS_HEALTH_FILE": ""}, DEFAULT_PATH),
        ({"SPORTS_NEWS_HEALTH_FILE": "/run/health"}, "/run/health"),
    ],
)
def test_health_path(environ: dict[str, str], expected: str) -> None:
    assert health_path(environ) == Path(expected)


def test_a_day_of_waiting_is_healthy_but_a_hanging_scraper_is_not(
    path: Path, clock: FakeClock
) -> None:
    health = HealthFile(path, clock)
    HealthClock(clock, health).sleep(24 * 3600)
    assert clock.sleeps == [24 * 3600]
    assert health.is_healthy()
    clock.passed += 3600
    assert not health.is_healthy()


def test_the_command_reads_the_file(path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv(PATH_VARIABLE, str(path))
    assert main() == 1
    HealthFile(path, SystemClock()).beat(0)
    assert main() == 0
