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
    safe_error,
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
    assert found[1].place == "section#article_body.text > div.promo-box-N"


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
        ("can't read https://www.abola.pt/noticias/segredo-1: 500", "www.abola.pt/noticias/..."),
        ("https://www.record.pt/a/detalhe/segredo?x=1; next", "www.record.pt/a/detalhe/...; next"),
        ("https://www.abola.pt", "www.abola.pt/..."),
    ],
)
def test_addresses_of_articles_are_hidden(text: str, expected: str) -> None:
    assert expected in hide(text)
    assert "segredo" not in hide(text)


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
        ]
    )
    assert found == {
        "abola: ERROR article failed: www.abola.pt/noticias/... no title": 2,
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


def test_unexpected_error_shows_only_its_place(
    monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    def stop(*_: object) -> list[str]:
        raise ValueError("Título segredo")

    monkeypatch.setattr("run.run", stop)
    assert main([]) == 2
    output = capsys.readouterr().out
    assert "ValueError at test_live.py:" in output
    assert "segredo" not in output
    assert safe_error(KeyError("segredo")) == "KeyError at "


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
