"""One part stops. No news is lost or saved twice, and the app works again without help.

These are the rows of "Our own parts" in ARCHITECTURE.md. A scraper that can't reach RabbitMQ
sends again at its next check, 5 minutes later. That is too slow for here, so its own tests do it.
"""

import pytest
from account import Account, sign_in
from app import App, Reader, news
from playwright.sync_api import Page


def _title(number: str) -> str:
    return f"Notícia de teste {number}"


def _arrives_once(reader: Reader, number: str) -> None:
    article = reader.wait_for_title(_title(number), seconds=120)
    assert len(reader.titled(_title(number))) == 1
    content = reader.get(f"/api/v1/articles/{article['id']}")["content"]
    assert content == [{"type": "paragraph", "text": f"Texto de teste {number}."}]


@pytest.mark.parametrize("part", ["middleware", "normalizer", "garage", "postgres", "redis"])
def test_news_arrives_after_a_part_was_away(
    app: App, reader: Reader, number: str, part: str
) -> None:
    old = f"{number}-before"
    app.publish(news(old))
    reader.wait_for_title(_title(old))
    app.stop_part(part)
    try:
        app.publish(news(number))
        reader.wait_for_title(_title(old), seconds=30)  # The user can still read.
        if part != "redis":
            assert reader.titled(_title(number)) == []
    finally:
        app.start_part(part)
    _arrives_once(reader, number)


def test_waiting_news_survives_a_restart_of_rabbitmq(app: App, reader: Reader, number: str) -> None:
    app.stop_part("middleware")
    try:
        app.publish(news(number))
        app.stop_part("rabbitmq")
    finally:
        app.start_part("rabbitmq")
        app.start_part("middleware")
    _arrives_once(reader, number)


def test_signed_in_users_continue_without_keycloak(
    app: App, reader: Reader, account: Account, visitor: Page
) -> None:
    app.stop_part("keycloak")
    try:
        assert reader.status("/api/v1/articles") == 200
    finally:
        app.start_part("keycloak")
    sign_in(visitor, account)


def test_restart_of_everything_keeps_news_and_sign_in(
    app: App, reader: Reader, number: str
) -> None:
    app.publish(news(number))
    before = reader.wait_for_title(_title(number))
    app.compose("down", "--timeout", "30")
    app.start()
    assert reader.status("/api/v1/me") == 200
    assert reader.wait_for_title(_title(number))["id"] == before["id"]
