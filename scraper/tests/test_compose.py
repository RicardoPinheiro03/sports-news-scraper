"""Checks compose.yaml with `docker compose config`. It starts nothing."""

import json
import os
import shutil
import subprocess
from pathlib import Path
from typing import Any

import pytest

ROOT = Path(__file__).parents[1]
DOCKER = shutil.which("docker") or ""


def _compose(env_file: Path, settings: str) -> subprocess.CompletedProcess[str]:
    env_file.write_text(settings, encoding="utf-8")
    command = [DOCKER, "compose", "--env-file", str(env_file), "-f", str(ROOT / "compose.yaml")]
    # Settings of this computer must not change the result.
    environ = {k: v for k, v in os.environ.items() if not k.startswith(("RABBITMQ_", "COMPOSE_"))}
    return subprocess.run(  # noqa: S603 - fixed command
        [*command, "config", "--format", "json"], capture_output=True, text=True, env=environ
    )


@pytest.fixture(autouse=True)
def _needs_compose() -> None:
    if not DOCKER or subprocess.run([DOCKER, "compose", "version"], capture_output=True).returncode:  # noqa: S603
        pytest.skip("docker compose is not installed")


@pytest.fixture
def services(tmp_path: Path) -> dict[str, Any]:
    done = _compose(tmp_path / "env", "RABBITMQ_USER=user\nRABBITMQ_PASSWORD=secret1\n")
    assert done.returncode == 0, done.stderr
    result: dict[str, Any] = json.loads(done.stdout)["services"]
    return result


@pytest.mark.parametrize("website", ["abola", "record"])
def test_scraper_service_is_locked_down(services: dict[str, Any], website: str) -> None:
    service = services[website]
    assert service["command"] == ["run", website]
    assert service["image"] == "sports-news-scraper"
    assert service["read_only"] is True
    assert service["tmpfs"] == ["/tmp"]  # noqa: S108
    assert service["cap_drop"] == ["ALL"]
    assert service["security_opt"] == ["no-new-privileges:true"]
    assert int(service["mem_limit"]) == 192 * 1024 * 1024
    assert service["cpus"] == 0.5
    assert service["restart"] == "unless-stopped"
    assert service["healthcheck"]["test"] == ["CMD", "python", "-m", "sports_news.health"]
    assert set(service["logging"]["options"]) == {"max-size", "max-file"}
    (volume,) = service["volumes"]
    assert (volume["target"], volume["read_only"]) == ("/config", True)
    assert Path(volume["source"]) == ROOT / "config"
    assert service["depends_on"]["rabbitmq"]["condition"] == "service_healthy"
    url = service["environment"]["SPORTS_NEWS_RABBITMQ_URL"]
    assert url == "amqp://user:secret1@rabbitmq:5672/%2F"


def test_rabbitmq_keeps_its_data_and_opens_no_port(services: dict[str, Any]) -> None:
    rabbitmq = services["rabbitmq"]
    assert rabbitmq["image"] == "rabbitmq:4-alpine"
    assert rabbitmq["hostname"] == "rabbitmq"
    assert rabbitmq["volumes"][0]["target"] == "/var/lib/rabbitmq"
    assert rabbitmq["volumes"][0]["type"] == "volume"
    assert "rabbitmq-diagnostics" in rabbitmq["healthcheck"]["test"]
    assert not any("ports" in service for service in services.values())


@pytest.mark.parametrize("settings", ["RABBITMQ_USER=user\n", "RABBITMQ_PASSWORD=secret1\n"])
def test_missing_setting_stops_compose_with_a_message(tmp_path: Path, settings: str) -> None:
    done = _compose(tmp_path / "env", settings)
    assert done.returncode != 0
    assert "see .env.example" in done.stderr


def test_example_file_has_no_password(tmp_path: Path) -> None:
    example = (ROOT / ".env.example").read_text(encoding="utf-8")
    assert "RABBITMQ_PASSWORD=\n" in example
    assert _compose(tmp_path / "env", example).returncode != 0
