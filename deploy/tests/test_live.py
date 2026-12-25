"""The parts of the run with real news that need no Docker. No secret word may reach the output."""

import json
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

import pytest
from pages import Text, describe, pieces
from run import (
    ProblemList,
    count_logs,
    describe_articles,
    describe_checks,
    hide,
    main,
    read_settings,
    write_clubs,
)
from storage import sign

PAGE = (
    '<section id="article_body" class="text"><p>Golo segredo {n} <b>aos</b> 60.</p>'
    '<div class="promo-box-77">Canal segredo</div><p><a href="/x">Outra segredo {n}</a></p>'
    "solto segredo<!-- nada --></section>"
)


def _text(number: int) -> Text:
    return Text(
        PAGE.format(n=number), [{"type": "paragraph", "text": f"Golo segredo {number} aos 60."}]
    )


def _article(**changes: Any) -> dict[str, Any]:  # noqa: ANN401 - JSON
    return {
        "id": 1,
        "title": "Título segredo",
        "status": "clean",
        "is_premium": False,
        "section": "Futebol",
        "raw_text_key": "abola/raw/1",
        "clean_text_key": "abola/clean/1",
        "published_at": "2026-12-24T12:00:00Z",
        "website": "abola",
        "clubs": ["benfica"],
        **changes,
    }


def test_pieces_are_cut_at_blocks_and_lose_nothing() -> None:
    found = pieces(PAGE.format(n=1))
    assert [(piece.text, piece.only_link) for piece in found] == [
        ("Golo segredo 1 aos 60.", False),
        ("Canal segredo", False),
        ("Outra segredo 1", True),
        ("solto segredo", False),
    ]
    assert found[1].chain == (("section", "#article_body", ".text"), ("div", ".promo-box-N"))


def test_description_shows_what_is_kept_and_repeated() -> None:
    lines = list(describe([_text(n) for n in range(3)]))
    place = "section#article_body.text > div.promo-box-N"
    assert f"     3     3      6     0     0     0  {place}  ['canal' 3]" in lines
    assert "     3    2    0  section#article_body.text > div.promo-box-N" in lines


def test_repeated_text_can_have_another_number() -> None:
    texts = [Text(f"<div>{n} fotos</div>", []) for n in (3, 12, 45)]
    assert "     3    2    0  div" in list(describe(texts))


def test_description_has_no_word_of_an_article() -> None:
    assert "segredo" not in "\n".join(describe([_text(n) for n in range(3)])).lower()


def test_name_of_only_one_article_is_hidden() -> None:
    raw = '<h2 id="segredo-lesao" class="t golo-segredo">Um</h2><golo-segredo>x</golo-segredo>'
    texts = [Text(f'<p class="t">{n}</p>', []) for n in range(3)]
    output = "\n".join(describe([Text(raw, []), *texts]))
    assert "hN" not in output
    assert "h2#*.t.*" in output
    assert "p.t" in output
    assert "segredo" not in output


def test_part_of_a_word_does_not_count_as_shown() -> None:
    blocks = [{"type": "paragraph", "text": "O público"}]
    lines = list(describe([Text("<p>O público</p><div>Pub</div>", blocks)]))
    assert "     1     1      1     0     0     1  div" in lines
    assert "     1     1      2     1     0     0  p" in lines


def test_no_texts() -> None:
    assert list(describe([])) == ["no article with text"]


def test_website_words_in_the_app_are_counted() -> None:
    blocks: list[dict[str, Any]] = [
        {"type": "paragraph", "text": "Leia também isto"},
        {"type": "list", "items": ["&nbsp;x"]},
    ]
    output = "\n".join(describe([Text("<p>a</p>", blocks)]))
    assert "'leia tambem' 1 (1)" in output
    assert "parts with broken letters or HTML: 1" in output


@pytest.mark.parametrize(
    ("text", "expected"),
    [
        (
            "can't read https://www.abola.pt/noticias/segredo-1: 500",
            "can't read www.abola.pt (article) 500",
        ),
        ("https://www.abola.pt/noticias/segredo-1/ x", "www.abola.pt (article) x"),
        ("https://www.abola.pt/noticias/segredo-1/amp", "www.abola.pt (article)"),
        ("https://www.abola.pt/noticias/golo,segredo;'-1?x=/a", "www.abola.pt (article)"),
        ("https://www.record.pt/a/detalhe/segredo?x=1; next", "www.record.pt (article) next"),
        ("https://www.record.pt/segredo/amp", "www.record.pt (other page)"),
        ("not allowed: abola://noticias/segredo-1", "not allowed: (another website) (other page)"),
        ("https://segredo.pt/x", "(another website) (other page)"),
        ("https://www.abola.pt/robots.txt: 500", "www.abola.pt/robots.txt 500"),
        ("https://www.abola.pt", "www.abola.pt (other page)"),
    ],
)
def test_addresses_of_articles_are_hidden(text: str, expected: str) -> None:
    assert hide(text) == expected


def test_logs_are_counted_without_titles() -> None:
    article = "https://www.abola.pt/noticias/segredo"
    found = count_logs(
        [
            f"abola-1  | 2026-12-25 10:00:00,123 ERROR article failed: {article}-1: no title",
            f"abola-1  | 2026-12-25 10:00:09,123 ERROR article failed: {article}-2: no title",
            "abola-1  | 2026-12-25 10:01:00,123 INFO next check in 300 seconds",
            f'abola-1  | 2026-12-25 10:01:00,123 ERROR check finished: {{"error":"{article}"}}',
            "middleware-1  | "
            + json.dumps({"level": "WARN", "msg": "cleaning failed", "reason": "r", "error": "x"}),
            "normalizer-1  | website=abola code=OK parts=3 warnings= ms=4",
            "normalizer-1  | something segredo",
            'middleware-1  | {"level":"WARN","msg":"segredo',
        ]
    )
    assert found == {
        "abola: ERROR article failed: www.abola.pt (article) no title": 2,
        "middleware: WARN (unreadable line) ": 1,
        "middleware: WARN cleaning failed r": 1,
        "normalizer: abola OK": 1,
    }


def test_good_checks_and_articles_have_no_problem() -> None:
    problems = ProblemList()
    row = {"found": 2, "new": 2, "failed": 0, "error": None, "seconds": 9}
    checks = [{"website": website, **row} for website in ("abola", "record")]
    articles = [_article(), _article(website="record", title="Outro")]
    lines = [*describe_checks(checks, problems), *describe_articles(articles, problems)]
    assert problems == []
    assert "abola, check 1: 2 found, 2 new, 0 failed, 9 seconds, error: None" in lines
    assert "segredo" not in "\n".join(lines)


@pytest.mark.parametrize(
    "changes",
    [
        {"status": "failed"},
        {"status": "raw"},
        {"is_premium": None},
        {"published_at": None},
        {"clean_text_key": None},
        {"title": "Segredo &amp; Filhos"},
    ],
)
def test_bad_article_is_a_problem(changes: dict[str, Any]) -> None:
    problems = ProblemList()
    list(describe_articles([_article(**changes), _article(website="record")], problems))
    assert len(problems) == 1


def test_missing_and_bad_checks_are_problems() -> None:
    problems = ProblemList()
    bad = {"website": "abola", "found": 2, "new": 1, "failed": 1, "error": None, "seconds": 9}
    list(describe_checks([bad], problems))
    assert problems == ["abola: check 1 had a failure", "record: no check has ended"]


def test_club_map_of_the_run(tmp_path: Path) -> None:
    write_clubs(["benfica"], tmp_path)
    assert (tmp_path / "clubs.toml").read_text("utf-8").count("benfica = ") == 2
    write_clubs([], tmp_path)
    assert (tmp_path / "clubs.toml").read_text("utf-8").count(" = ") == 36
    with pytest.raises(SystemExit, match="no 'nobody'"):
        write_clubs(["nobody"], tmp_path)


def test_capitals_with_a_tilde_are_not_strange() -> None:
    problems = ProblemList()
    articles = [_article(title="NÃO HÁ CAMPEÃO"), _article(website="record", title="SÃO PAULO")]
    list(describe_articles(articles, problems))
    assert problems == []
    blocks = [{"type": "paragraph", "text": text} for text in ("NÃO", "nÃ£o", "Ã‰poca")]
    assert "parts with broken letters or HTML: 2" in list(describe([Text("<p>a</p>", blocks)]))


@pytest.mark.parametrize(
    ("error", "code"), [(ValueError("Título segredo"), 2), (KeyboardInterrupt("segredo"), 130)]
)
def test_unexpected_error_shows_only_its_place_and_keeps_the_problems(
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
    error: BaseException,
    code: int,
) -> None:
    def stop(*args: Any) -> None:  # noqa: ANN401 - the arguments do not matter
        args[-1].append("found before")
        raise error

    monkeypatch.setattr("run.run", stop)
    assert main([]) == code
    output = "".join(capsys.readouterr())
    assert f"the run stopped: {type(error).__name__} at test_live.py:" in output
    assert "found before" in output
    assert "segredo" not in output


class _BrokenApp:
    """An app that can't start, and whose logs can't be read."""

    removed = 0

    def __init__(self, folder: Path, **_: str) -> None:
        (folder / "env").write_text("A=1\n", "utf-8")

    def start(self) -> None:
        raise ValueError

    def compose(self, *_: str) -> str:
        raise OSError

    def remove(self) -> None:
        _BrokenApp.removed += 1


def test_containers_are_removed_also_when_the_logs_fail(
    monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    monkeypatch.setattr("run.App", _BrokenApp)
    assert main([]) == 2
    output = capsys.readouterr().out
    assert "no logs: OSError" in output
    assert "the run stopped: ValueError" in output
    assert _BrokenApp.removed == 2  # Before the start, and at the end.


class _LiveApp:
    """An app that runs. Only questions are allowed."""

    def sql(self, query: str) -> str:
        if "FROM checks" in query:
            row = {"found": 1, "new": 0, "failed": 0, "error": None, "seconds": 9}
            return json.dumps(
                [{"website": website, **row} for website in ("abola", "record") for _ in range(9)]
            )
        texts = {"raw_text_key": None, "clean_text_key": None, "is_premium": True}
        return json.dumps([_article(**texts), _article(**texts, website="record")])

    def compose(self, *args: str) -> str:
        assert args[0] in ("logs", "ps")
        return "normalizer-1  | website=abola code=OK parts=3 ms=4" if args[0] == "logs" else ""

    def run(self, *_: str) -> str:
        return ""


def test_app_that_runs_is_only_described(
    monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    monkeypatch.setattr("run.RunningApp", _LiveApp)
    monkeypatch.setattr("run.read_settings", lambda _: {})
    assert main(["--running"]) == 0
    output = capsys.readouterr().out
    assert "record, check 5:" in output
    assert "check 6:" not in output
    assert "normalizer: abola OK" in output


def test_settings_are_read_from_the_file(tmp_path: Path) -> None:
    (tmp_path / "env").write_text("# note\nA_KEY=x=y\n\n", "utf-8")
    assert read_settings(tmp_path / "env") == {"A_KEY": "x=y"}


def test_signature_is_the_one_of_the_aws_example() -> None:
    # Made with botocore 1.45 for the same input.
    headers = sign(
        "http://127.0.0.1:3900/articles/abola/raw/abc",
        "GK1",
        "secret",
        datetime(2026, 12, 25, 10, 0, tzinfo=UTC),
    )
    assert headers["x-amz-date"] == "20261225T100000Z"
    assert headers["authorization"].endswith(
        "Signature=6d3c3485bf68fab61f9532585a3cb68c4c295dc114bbc209733bb06a073c6a11"
    )
