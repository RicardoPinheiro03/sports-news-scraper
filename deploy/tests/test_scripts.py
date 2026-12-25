import re
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).parents[1]


def _run(script: Path, *args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run([script, *args], capture_output=True, text=True, check=False)


@pytest.fixture
def folder(tmp_path: Path) -> Path:
    for name in ("new-env.sh", ".env.example"):
        shutil.copy(ROOT / name, tmp_path)
    return tmp_path


def _values(file: Path) -> dict[str, str]:
    return dict(re.findall(r"^([A-Z_]+)=(.*)$", file.read_text("utf-8"), re.MULTILINE))


def test_new_env_fills_in_each_secret(folder: Path) -> None:
    assert _run(folder / "new-env.sh").returncode == 0
    example, values = _values(folder / ".env.example"), _values(folder / ".env")
    assert values.keys() == example.keys()
    secrets = [values[name] for name in example if example[name] == ""]
    assert len(set(secrets)) == len(secrets) > 10
    assert {name: values[name] for name in example if example[name]} == {
        name: value for name, value in example.items() if value
    }
    for name, value in values.items():
        if example[name] == "":
            pattern = r"GK[0-9a-f]{24}" if name.endswith("_KEY") else r"[0-9a-f]{64}"
            assert re.fullmatch(pattern, value), name


def test_new_env_is_only_for_the_owner(folder: Path) -> None:
    _run(folder / "new-env.sh")
    assert (folder / ".env").stat().st_mode & 0o777 == 0o600


def test_new_env_never_replaces_a_file(folder: Path) -> None:
    (folder / ".env").write_text("OLD=1\n", "utf-8")
    done = _run(folder / "new-env.sh")
    assert done.returncode == 1
    assert "already exists" in done.stderr
    assert (folder / ".env").read_text("utf-8") == "OLD=1\n"


def test_new_env_for_the_internet_adds_only_the_two_names(folder: Path) -> None:
    done = _run(folder / "new-env.sh", "--public", "news.example.com", "login.example.com")
    assert done.returncode == 0
    values = _values(folder / ".env")
    assert values.keys() - _values(folder / ".env.example").keys() == {
        "COMPOSE_FILE",
        "APP_HOST",
        "SIGN_IN_HOST",
    }
    assert values["COMPOSE_FILE"] == "compose.yaml:compose.public.yaml"
    assert values["APP_HOST"] == "news.example.com"
    assert values["SIGN_IN_HOST"] == "login.example.com"


@pytest.mark.parametrize(
    "name", ["a.duckdns.org", "news.1-2-3-4.sslip.io", "xn--notcias-8ya.pt", "a" * 63 + ".pt"]
)
def test_new_env_takes_every_normal_name(folder: Path, name: str) -> None:
    assert _run(folder / "new-env.sh", "--public", name, "login.example.com").returncode == 0


BAD_NAMES = [
    "", "localhost", "1.2.3.4", "https://a.pt", "a.pt/", "a.pt:80", "A.pt", "a b.pt", "a..pt",
    ".a.pt", "a.pt.", "-a.pt", "a-.pt", "a.pt\nX=1", "$HOME.pt", "a_b.pt", "a." + "b" * 64,
    "a." * 130 + "pt",
]  # fmt: skip


@pytest.mark.parametrize("name", BAD_NAMES)
def test_new_env_refuses_a_bad_name(folder: Path, name: str) -> None:
    for names in ([name, "login.example.com"], ["news.example.com", name]):
        done = _run(folder / "new-env.sh", "--public", *names)
        assert done.returncode == 2
        assert "usage" in done.stderr
    assert not (folder / ".env").exists()


@pytest.mark.parametrize(
    "args",
    [["--public"], ["--public", "a.pt"], ["--public", "a.pt", "a.pt"], ["--other"], ["a", "b"]],
)
def test_new_env_refuses_bad_arguments(folder: Path, args: list[str]) -> None:
    done = _run(folder / "new-env.sh", *args)
    assert done.returncode == 2
    assert "usage" in done.stderr
    assert not (folder / ".env").exists()


@pytest.mark.parametrize(
    "args",
    [[], ["ana", "rui"], ["Ana"], ['a"b'], ["-x"], ["a b"], [""], ["a"], ["a" * 31], ["ana\nrui"]],
)
def test_add_user_refuses_a_bad_name(args: list[str]) -> None:
    done = _run(ROOT / "add-user.sh", *args)
    assert done.returncode == 2
    assert "usage" in done.stderr
