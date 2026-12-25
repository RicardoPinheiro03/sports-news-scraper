"""What must not be possible."""

import json

import pytest
from app import App

REACH = """
import socket
print(socket.gethostbyname("www.abola.pt"), socket.gethostbyname("www.record.pt"))
try:
    socket.create_connection(("1.1.1.1", 443), timeout=5)
except OSError:
    print("no way out")
"""


def test_only_two_ports_are_open_and_only_for_this_computer(app: App) -> None:
    ports = {
        (port["URL"], port["PublishedPort"])
        for line in app.compose("ps", "--format", "json").splitlines()
        for port in json.loads(line)["Publishers"] or []
        if port["PublishedPort"]
    }
    assert ports == {("127.0.0.1", 18080), ("127.0.0.1", 18180)}


def test_made_up_news_never_touches_a_real_website(app: App) -> None:
    (website,) = app.compose("exec", "-T", "demo-website", "hostname", "-i").split()
    for scraper in ("abola-demo", "record-demo"):
        output = app.compose("exec", "-T", scraper, "python", "-c", REACH)
        assert output.splitlines() == [f"{website} {website}", "no way out"]


def test_backend_can_only_read(app: App) -> None:
    write = "BEGIN READ WRITE; UPDATE articles SET title = 'x'"
    with pytest.raises(AssertionError, match="permission denied"):
        app.sql(write, user="news_reader")
    assert app.sql("SELECT count(*) >= 0 FROM visible_articles", user="news_reader") == "t"
    bucket = app.compose("exec", "-T", "garage", "/garage", "bucket", "info", "articles")
    (rights,) = [line.split()[0] for line in bucket.splitlines() if "backend" in line.split()]
    assert rights == "R"


@pytest.mark.parametrize(
    ("user", "database"),
    [("middleware", "keycloak"), ("news_reader", "keycloak"), ("keycloak", "news")],
)
def test_news_and_accounts_are_apart(app: App, user: str, database: str) -> None:
    with pytest.raises(AssertionError, match="permission denied for database"):
        app.sql("SELECT 1", user=user, database=database)
