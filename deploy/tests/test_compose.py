"""Checks compose.yaml with `docker compose config`. It starts nothing."""

import json
import os
import re
import subprocess
import tomllib
from pathlib import Path
from typing import Any

import pytest

ROOT = Path(__file__).parents[1]
EXAMPLE = (ROOT / ".env.example").read_text("utf-8")
NAMES = re.findall(r"^([A-Z_]+)=", EXAMPLE, re.MULTILINE)
SECRETS = re.findall(r"^([A-Z_]+)=$", EXAMPLE, re.MULTILINE)
JOBS = {"database-reader", "storage-reader"}
OUR_APPS = {"middleware", "normalizer", "backend", "web"}


def _config(folder: Path, settings: str) -> subprocess.CompletedProcess[str]:
    env_file = folder / "env"
    env_file.write_text(settings, "utf-8")
    # Settings of this computer must not change the result.
    environ = {
        k: v for k, v in os.environ.items() if k not in {*NAMES, *PUBLIC} and k[:8] != "COMPOSE_"
    }
    return subprocess.run(
        ["docker", "compose", "--env-file", str(env_file), "config", "--format", "json"],
        capture_output=True,
        text=True,
        cwd=ROOT,
        env=environ,
        check=False,
    )


def _settings(**changes: str) -> str:
    values = {name: f"value-of-{name.lower()}" for name in SECRETS} | changes
    # The last line of a name wins.
    return EXAMPLE + "".join(f"{name}={value}\n" for name, value in values.items())


def _services(folder: Path, **changes: str) -> dict[str, Any]:
    done = _config(folder, _settings(**changes))
    assert done.returncode == 0, done.stderr
    result: dict[str, Any] = json.loads(done.stdout)["services"]
    return result


@pytest.fixture
def services(tmp_path: Path) -> dict[str, Any]:
    return _services(tmp_path)


def test_one_scraper_for_each_website_and_only_the_chosen_ones(tmp_path: Path) -> None:
    demo = set(_services(tmp_path)) - set(_services(tmp_path, COMPOSE_PROFILES="live"))
    live = set(_services(tmp_path, COMPOSE_PROFILES="live")) - set(_services(tmp_path))
    assert demo == {"abola-demo", "record-demo", "demo-website"}
    assert live == {"abola", "record"}


def test_live_scrapers_use_the_real_club_map_and_no_other_certificate(tmp_path: Path) -> None:
    services = _services(tmp_path, COMPOSE_PROFILES="live")
    for name in ("abola", "record"):
        service = services[name]
        assert service["command"] == ["run", name]
        (volume,) = service["volumes"]
        assert Path(volume["source"]) == ROOT.parent / "scraper" / "config"
        assert "SSL_CERT_FILE" not in service["environment"]
        assert set(service["networks"]) == {"websites"}


def test_demo_scrapers_are_in_a_network_without_internet(tmp_path: Path) -> None:
    config = json.loads(_config(tmp_path, _settings()).stdout)
    assert config["networks"]["demo"]["internal"] is True
    for name in ("abola-demo", "record-demo", "demo-website"):
        assert set(config["services"][name]["networks"]) == {"demo"}, name
    assert config["services"]["record-demo"]["command"] == ["run", "record"]


def test_scrapers_wait_for_the_queues_of_the_middleware(tmp_path: Path) -> None:
    services = _services(tmp_path, COMPOSE_PROFILES="demo,live")
    for name in ("abola", "record", "abola-demo", "record-demo"):
        assert services[name]["depends_on"]["middleware"]["condition"] == "service_healthy", name


def test_ports_are_open_only_for_this_computer(services: dict[str, Any]) -> None:
    ports = {name: service["ports"] for name, service in services.items() if "ports" in service}
    assert set(ports) == {"web", "keycloak"}
    assert all(port["host_ip"] == "127.0.0.1" for port in [*ports["web"], *ports["keycloak"]])


def test_changed_ports_change_all_addresses(tmp_path: Path) -> None:
    services = _services(tmp_path, APP_PORT="9001", SIGN_IN_PORT="9002")
    backend, keycloak = (services[name]["environment"] for name in ("backend", "keycloak"))
    assert backend["APP_URL"] == keycloak["APP_URL"] == "http://localhost:9001"
    assert keycloak["KC_HOSTNAME"] == "http://localhost:9002"
    assert backend["KEYCLOAK_ISSUER"] == "http://localhost:9002/realms/sports-news"
    assert services["web"]["ports"][0]["published"] == "9001"
    assert services["keycloak"]["ports"][0]["published"] == "9002"


PUBLIC = {
    "COMPOSE_FILE": "compose.yaml:compose.public.yaml",
    "APP_HOST": "news.example.com",
    "SIGN_IN_HOST": "login.example.com",
}


def test_public_mode_opens_only_the_web_server(tmp_path: Path) -> None:
    services = _services(tmp_path, **PUBLIC)
    ports = {
        (name, port.get("host_ip"), port["published"], port["target"])
        for name, service in services.items()
        for port in service.get("ports", [])
    }
    assert ports == {
        ("web", None, "80", 8080),
        ("web", None, "443", 8443),
        ("keycloak", "127.0.0.1", "8180", 8080),
    }


def test_public_mode_uses_the_two_names_everywhere(tmp_path: Path) -> None:
    services = _services(tmp_path, **PUBLIC)
    backend, keycloak, web = (
        services[name]["environment"] for name in ("backend", "keycloak", "web")
    )
    assert backend["APP_URL"] == keycloak["APP_URL"] == "https://news.example.com"
    assert keycloak["KC_HOSTNAME"] == "https://login.example.com"
    assert backend["KEYCLOAK_ISSUER"] == "https://login.example.com/realms/sports-news"
    assert (web["APP_HOST"], web["SIGN_IN_HOST"]) == ("news.example.com", "login.example.com")
    for service in services.values():
        assert "http://localhost:8080" not in (service.get("environment") or {}).values()


def test_public_mode_keeps_the_limits_and_the_certificates(tmp_path: Path) -> None:
    normal, public = _services(tmp_path), _services(tmp_path, **PUBLIC)
    assert public.keys() == normal.keys()
    for name in ("web", "keycloak", "backend"):
        for limit in ("read_only", "cap_drop", "security_opt", "mem_limit", "logging"):
            assert public[name].get(limit) == normal[name].get(limit), (name, limit)
    (volume,) = public["web"]["volumes"]
    assert (volume["type"], volume["target"]) == ("volume", "/certificates")
    assert public["web"]["environment"]["XDG_DATA_HOME"] == "/certificates"
    assert public["web"]["environment"]["CERTIFICATES"] == ""


OPEN = "compose.yaml:compose.public.yaml:compose.open.yaml"


def test_news_is_open_only_with_the_file_for_it(tmp_path: Path) -> None:
    for changes in ({}, PUBLIC):
        backend = _services(tmp_path, **changes)["backend"]
        assert "SIGN_IN_REQUIRED" not in backend["environment"]
    for files in ("compose.yaml:compose.open.yaml", OPEN):
        backend = _services(tmp_path, **PUBLIC | {"COMPOSE_FILE": files})["backend"]
        assert backend["environment"]["SIGN_IN_REQUIRED"] == "false"


def test_real_scrapers_never_start_while_the_news_is_open(tmp_path: Path) -> None:
    both = {"COMPOSE_PROFILES": "demo,live"}
    closed = _services(tmp_path, **PUBLIC | both)
    opened = _services(tmp_path, **PUBLIC | both | {"COMPOSE_FILE": OPEN})
    stopped = {name for name, service in opened.items() if service.get("scale") == 0}
    assert stopped == {
        name for name, service in closed.items() if service.get("profiles") == ["live"]
    }
    assert stopped == {"abola", "record"}


@pytest.mark.parametrize("name", ["APP_HOST", "SIGN_IN_HOST"])
def test_public_mode_does_not_start_without_a_name(tmp_path: Path, name: str) -> None:
    done = _config(tmp_path, _settings(**PUBLIC | {name: ""}))
    assert done.returncode != 0
    assert name in done.stderr
    assert "--public" in done.stderr


def test_every_part_has_limits(tmp_path: Path) -> None:
    for name, service in _services(tmp_path, COMPOSE_PROFILES="demo,live").items():
        assert "no-new-privileges:true" in service["security_opt"], name
        assert set(service["logging"]["options"]) == {"max-size", "max-file"}, name
        if name not in JOBS:
            assert int(service["mem_limit"]) <= 1024**3, name
            assert service["restart"] == "unless-stopped", name


def test_our_apps_have_no_rights_on_the_system(tmp_path: Path) -> None:
    services = _services(tmp_path, COMPOSE_PROFILES="demo,live")
    for name in OUR_APPS | {"abola", "record", "abola-demo", "record-demo", "demo-website"}:
        assert services[name]["read_only"] is True, name
        assert services[name]["cap_drop"] == ["ALL"], name


def test_job_leaves_no_volume_behind(services: dict[str, Any]) -> None:
    # The image of PostgreSQL makes a volume at this place when nothing else is there.
    assert services["database-reader"]["tmpfs"] == ["/var/lib/postgresql/data"]


def test_backend_gets_only_the_read_only_users(services: dict[str, Any]) -> None:
    environment = services["backend"]["environment"]
    assert environment["DATABASE_USER"] == "news_reader"
    assert environment["STORAGE_ACCESS_KEY"] == "value-of-storage_read_key"
    writers = ("MIDDLEWARE_DB_PASSWORD", "POSTGRES_PASSWORD", "STORAGE_WRITE_SECRET")
    for name in writers:
        assert f"value-of-{name.lower()}" not in environment.values()


@pytest.mark.parametrize("name", [*SECRETS, "RABBITMQ_USER"])
def test_missing_secret_stops_the_start_with_a_message(tmp_path: Path, name: str) -> None:
    done = _config(tmp_path, _settings(**{name: ""}))
    assert done.returncode != 0
    assert name in done.stderr
    # The user name of RabbitMQ is also in the file of the scraper, with its own message.
    assert "new-env.sh" in done.stderr or name.startswith("RABBITMQ_")


def test_guide_deletes_the_scrapers_of_both_kinds_of_news() -> None:
    commands = re.findall(
        r"docker compose .*down --volumes", (ROOT / "README.md").read_text("utf-8")
    )
    assert set(commands) == {'docker compose --profile "*" down --volumes'}


def test_demo_clubs_are_real_clubs() -> None:
    demo = tomllib.loads((ROOT / "demo/config/clubs.toml").read_text("utf-8"))
    real = tomllib.loads((ROOT.parent / "scraper/config/clubs.toml").read_text("utf-8"))
    for website, clubs in demo.items():
        assert clubs.items() <= real[website].items()
