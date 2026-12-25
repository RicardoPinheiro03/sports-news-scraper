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


@pytest.mark.parametrize(
    "args",
    [[], ["ana", "rui"], ["Ana"], ['a"b'], ["-x"], ["a b"], [""], ["a"], ["a" * 31], ["ana\nrui"]],
)
def test_add_user_refuses_a_bad_name(args: list[str]) -> None:
    done = _run(ROOT / "add-user.sh", *args)
    assert done.returncode == 2
    assert "usage" in done.stderr
