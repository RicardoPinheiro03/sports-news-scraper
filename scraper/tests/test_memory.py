import pytest

from sports_news.memory import DAY, HOUR, Failure, Memory
from tests.conftest import FakeClock

URL = "https://www.abola.pt/noticias/a-1"
CLUBS = frozenset({"porto"})


@pytest.fixture
def memory(clock: FakeClock) -> Memory:
    return Memory(clock)


def test_news_is_what_was_not_there_in_the_last_day(memory: Memory, clock: FakeClock) -> None:
    assert memory.has_news({"a": "A", "b": "B"})
    assert not memory.has_news({"b": "B"})
    assert not memory.has_news({"a": "A"})
    assert memory.has_news({"a": "New title"})
    clock.passed += DAY
    assert not memory.has_news({"a": "New title"})  # It is old, but the page still shows it.
    assert memory.has_news({"b": "B"})


def test_a_sent_article_is_forgotten_a_day_after_it_was_listed(
    memory: Memory, clock: FakeClock
) -> None:
    memory.update_listed([(URL, "A")])
    memory.mark_sent(URL, ["A"], CLUBS)
    clock.passed += 3 * DAY
    memory.update_listed([(URL, "A")])
    clock.passed += DAY - 1
    memory.update_listed([])
    assert memory.was_sent(URL, ["A"], CLUBS)
    clock.passed += 1
    memory.update_listed([])
    assert not memory.was_sent(URL, ["A"], CLUBS)
    assert memory.sent_clubs(URL) == frozenset()


def test_an_article_is_sent_again_for_a_new_title_or_club(memory: Memory) -> None:
    memory.update_listed([(URL, "A"), (URL, "B")])
    memory.mark_sent(URL, ["A"], CLUBS)
    assert memory.was_sent(URL, ["A"], [])
    # One club page still has the old title, but the other one has a new title.
    assert not memory.was_sent(URL, ["A", "B"], CLUBS)
    assert not memory.was_sent(URL, ["B"], CLUBS)
    assert not memory.was_sent(URL, ["A"], ["braga"])
    memory.mark_sent(URL, ["B"], CLUBS)
    assert memory.was_sent(URL, ["A", "B"], CLUBS)
    assert memory.was_sent(URL, ["A"], CLUBS)  # A website can switch between two saved pages.


@pytest.mark.parametrize(
    ("kind", "tries", "wait"),
    [
        (Failure.TEMPORARY, 3, HOUR),
        (Failure.BROKEN, 3, DAY),
        (Failure.BLOCKED, 2, 7 * DAY),
    ],
)
def test_waits_after_too_many_failures(
    memory: Memory, clock: FakeClock, kind: Failure, tries: int, wait: float
) -> None:
    for _ in range(tries):
        assert memory.wait_time(URL, "A") == 0
        memory.mark_failed(URL, "A", kind)
    assert memory.wait_time(URL, "A") == wait
    assert memory.wait_time(URL, "New title") == 0
    memory.update_listed([])
    clock.passed += wait - 1
    memory.update_listed([])  # The wait stays, also when the page is not listed.
    assert memory.wait_time(URL, "A") == 1
    clock.passed += 1
    assert memory.wait_time(URL, "A") == 0


def test_says_which_failure_makes_a_page_wait(memory: Memory, clock: FakeClock) -> None:
    assert memory.waits_for("page", "") is None
    for _ in range(3):
        assert memory.waits_for("page", "") is None
        memory.mark_failed("page", "", Failure.TEMPORARY)
    assert memory.waits_for("page", "") is Failure.TEMPORARY
    clock.sleep(3600)
    assert memory.waits_for("page", "") is None
    for _ in range(3):
        memory.mark_failed("page", "", Failure.BROKEN)
    assert memory.waits_for("page", "") is Failure.BROKEN


def test_used_tries_stay_used_until_a_good_answer(memory: Memory, clock: FakeClock) -> None:
    for _ in range(3):
        assert not memory.has_used_tries("page", "", Failure.TEMPORARY)
        memory.mark_failed("page", "", Failure.TEMPORARY)
    clock.sleep(3600)
    assert memory.has_used_tries("page", "", Failure.TEMPORARY)
    assert not memory.has_used_tries("page", "", Failure.BROKEN)
    memory.mark_good("page", "")
    assert not memory.has_used_tries("page", "", Failure.TEMPORARY)


def test_a_good_answer_deletes_the_failures(memory: Memory) -> None:
    for _ in range(5):
        memory.mark_failed(URL, "A", Failure.BLOCKED)
        memory.mark_good(URL, "A")
    assert memory.wait_time(URL, "A") == 0


def test_memory_does_not_grow_without_limit(memory: Memory, clock: FakeClock) -> None:
    for number in range(2000):
        page = (f"{URL}{number}", "A")
        memory.has_news(dict([page]))
        memory.update_listed([page])
        if number % 2:
            memory.mark_sent(page[0], ["A"], CLUBS)
        else:
            memory.mark_failed(*page, Failure.BROKEN)
        clock.passed += HOUR
    for name in ("_latest", "_listed", "_sent", "_tries"):
        assert len(getattr(memory, name)) <= 25
