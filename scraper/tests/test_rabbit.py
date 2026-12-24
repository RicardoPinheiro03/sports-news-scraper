"""The messages to RabbitMQ. A fake connection takes the place of the server."""

import logging
from datetime import UTC, datetime
from typing import Any

import httpx
import pika
import pytest
from pika import exceptions

from sports_news import cli, rabbit
from sports_news.errors import BrokerUrlError, PublishError
from sports_news.fetcher import Fetcher
from sports_news.models import Article, CheckReport
from sports_news.rabbit import RabbitPublisher, connection_factory
from sports_news.scraper import Scraper
from tests.conftest import CLUB_MAP, FakeClock, FakeWebsite, approved, fixture

SEEN = datetime(2026, 7, 1, tzinfo=UTC)
SECRET = "s3cr3t-pw"  # noqa: S105 - Not a real one.
URL = f"amqp://news-user:{SECRET}@rabbit:5672/"
CLUB = "/futebol/benfica-1"


class FakeBroker:
    """Makes connections, and remembers what they send."""

    def __init__(self) -> None:
        self.connections: list[FakeConnection] = []
        self.declared: list[tuple[str, str, bool]] = []
        self.messages: list[tuple[str, bytes, pika.BasicProperties]] = []
        self.failures: list[Exception] = []
        """The next publishes fail with these errors."""
        self.down: Exception | None = None
        self.unbound: set[str] = set()
        """Routing keys that no queue receives."""

    def __call__(self) -> Any:  # noqa: ANN401 - It stands in for a pika connection.
        if self.down:
            raise self.down
        self.connections.append(FakeConnection(self))
        return self.connections[-1]

    def keys(self) -> list[str]:
        return [key for key, _, _ in self.messages]


class FakeConnection:
    def __init__(self, broker: FakeBroker) -> None:
        self.broker = broker
        self.is_open = True
        self.confirms = False

    def channel(self) -> "FakeConnection":
        return self

    def confirm_delivery(self) -> None:
        self.confirms = True

    def exchange_declare(self, exchange: str, exchange_type: str, durable: bool) -> None:
        self.broker.declared.append((exchange, exchange_type, durable))

    def basic_publish(
        self,
        exchange: str,
        routing_key: str,
        body: bytes,
        properties: pika.BasicProperties,
        mandatory: bool,
    ) -> None:
        assert (exchange, mandatory, self.confirms, self.is_open) == ("news", True, True, True)
        if self.broker.failures:
            raise self.broker.failures.pop(0)
        if routing_key in self.broker.unbound:
            raise exceptions.UnroutableError([])
        self.broker.messages.append((routing_key, body, properties))

    def close(self) -> None:
        self.is_open = False


def article() -> Article:
    return Article(
        newspaper="A Bola",
        website="abola",
        url="https://www.abola.pt/noticias/a-1",
        title_raw="Águia voa",
        tags=("benfica",),
        seen_at=SEEN,
    )


def check_report() -> CheckReport:
    return CheckReport(website="record", started_at=SEEN, ended_at=SEEN, found=2)


@pytest.fixture
def broker() -> FakeBroker:
    return FakeBroker()


@pytest.fixture
def publisher(broker: FakeBroker) -> RabbitPublisher:
    return RabbitPublisher(broker)


@pytest.fixture
def scraper(
    website: FakeWebsite, fetcher: Fetcher, publisher: RabbitPublisher, clock: FakeClock
) -> Scraper:
    links = '<main><h2><a href="/noticias/a-1">Um</a></h2></main>'
    website.pages |= {
        "/ultimas-noticias": httpx.Response(200, html=links),
        CLUB: httpx.Response(200, html=links),
        "/noticias/a-1": httpx.Response(200, content=fixture("abola", "article")),
    }
    clubs = {"benfica": "https://www.abola.pt" + CLUB}
    return Scraper(approved("abola"), lambda: clubs, fetcher, publisher, clock)


def test_messages_follow_the_contract(broker: FakeBroker, publisher: RabbitPublisher) -> None:
    assert not broker.connections
    publisher.publish(article())
    publisher.report(check_report())
    assert len(broker.connections) == 1
    assert broker.declared == [("news", "topic", True)]
    assert broker.keys() == ["article.abola", "check.record"]
    for _, _, properties in broker.messages:
        assert (properties.content_type, properties.delivery_mode) == ("application/json", 2)
    assert Article.model_validate_json(broker.messages[0][1]) == article()
    assert broker.messages[0][1] == article().model_dump_json().encode("utf-8")
    assert broker.messages[1][1] == check_report().model_dump_json().encode("utf-8")


def test_close_closes_the_connection_once(broker: FakeBroker, publisher: RabbitPublisher) -> None:
    publisher.close()
    publisher.publish(article())
    publisher.close()
    publisher.close()
    assert [c.is_open for c in broker.connections] == [False]


@pytest.mark.parametrize(
    "failure",
    [
        exceptions.StreamLostError("lost"),
        exceptions.AMQPHeartbeatTimeout(),
        exceptions.ConnectionWrongStateError(),
        exceptions.ChannelWrongStateError(),
        exceptions.ChannelClosedByBroker(404, "no exchange"),
        ConnectionResetError(),
    ],
)
def test_a_closed_connection_is_opened_again_once(
    broker: FakeBroker, publisher: RabbitPublisher, failure: Exception
) -> None:
    publisher.publish(article())
    broker.failures = [failure]
    publisher.publish(article())
    assert [c.is_open for c in broker.connections] == [False, True]
    assert len(broker.messages) == 2


def test_there_is_only_one_more_try(broker: FakeBroker, publisher: RabbitPublisher) -> None:
    broker.failures = [exceptions.StreamLostError("lost") for _ in range(3)]
    with pytest.raises(PublishError, match="StreamLostError"):
        publisher.publish(article())
    assert [c.is_open for c in broker.connections] == [False, False]
    assert len(broker.failures) == 1


@pytest.mark.parametrize(
    ("failure", "message"),
    [
        (exceptions.UnroutableError([]), "no queue receives article.abola"),
        (exceptions.NackError([]), "refused article.abola"),
    ],
)
def test_a_refused_message_is_not_tried_again(
    broker: FakeBroker, publisher: RabbitPublisher, failure: Exception, message: str
) -> None:
    broker.failures = [failure]
    with pytest.raises(PublishError, match=message):
        publisher.publish(article())
    publisher.publish(article())
    assert len(broker.connections) == 1


def test_an_article_without_a_queue_is_sent_at_the_next_check(
    scraper: Scraper, broker: FakeBroker
) -> None:
    broker.unbound = {"article.abola"}
    report, _ = scraper.check()
    assert (report.new, report.failed) == (0, 1)
    assert report.error == "no queue receives article.abola"
    assert broker.keys() == ["check.abola"]

    broker.unbound = set()
    report, _ = scraper.check()
    assert (report.new, report.failed, report.error) == (1, 0, None)
    assert broker.keys() == ["check.abola", "article.abola", "check.abola"]
    assert CheckReport.model_validate_json(broker.messages[-1][1]) == report


class StopLoop(BaseException):
    pass


class TwoChecks(FakeClock):
    def sleep(self, seconds: float) -> None:
        super().sleep(seconds)
        if sum(s >= 300 for s in self.sleeps) == 2:  # Short sleeps are between requests.
            raise StopLoop


@pytest.mark.parametrize("clock", [TwoChecks()])
def test_a_report_that_nobody_gets_does_not_stop_the_loop(
    scraper: Scraper, broker: FakeBroker, clock: TwoChecks, caplog: pytest.LogCaptureFixture
) -> None:
    broker.unbound = {"check.abola"}
    with pytest.raises(StopLoop):
        scraper.run_forever()
    assert broker.keys() == ["article.abola"]
    warnings = [r.getMessage() for r in caplog.records if r.levelno == logging.WARNING]
    assert warnings == ["can't send the check report: no queue receives check.abola"] * 2


def test_an_unexpected_report_error_shows_only_its_type(
    fetcher: Fetcher, clock: FakeClock, caplog: pytest.LogCaptureFixture
) -> None:
    class Broken(RabbitPublisher):
        def report(self, report: CheckReport) -> None:
            raise RuntimeError(URL)

    Scraper(approved("abola"), dict, fetcher, Broken(FakeBroker()), clock).check()
    assert "can't send the check report: RuntimeError" in caplog.text
    assert SECRET not in caplog.text


@pytest.mark.parametrize(
    "failure",
    [
        exceptions.ProbableAccessDeniedError(f"refused for user 'news-user' {URL}"),
        exceptions.AMQPConnectionError(URL),
        ValueError(URL),
    ],
)
def test_errors_do_not_show_the_secret(
    broker: FakeBroker, publisher: RabbitPublisher, failure: Exception
) -> None:
    broker.down = failure
    with pytest.raises(PublishError) as caught:
        publisher.publish(article())
    assert str(caught.value) == f"can't send to RabbitMQ: {type(failure).__name__}"
    assert caught.value.__suppress_context__ and caught.value.__cause__ is None


@pytest.mark.parametrize(
    "url",
    [
        f"rabbit:{SECRET}",
        f"http://user:{SECRET}@rabbit/",
        f"amqp://:{SECRET}",
        f"amqp://user:{SECRET}/x@rabbit",
        f"amqp://user:{SECRET}#x@rabbit",
        f"amqp://user:{SECRET}@rabbit:port/",
        f"amqp://user:{SECRET}@[rabbit/",
        f"amqp://user:{SECRET}@rabbit/?heartbeat={SECRET}",
    ],
)
def test_a_broken_url_stops_the_command_without_showing_it(
    url: str, monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture[str]
) -> None:
    with pytest.raises(BrokerUrlError) as caught:
        connection_factory(url)
    assert SECRET not in str(caught.value) and caught.value.__suppress_context__

    monkeypatch.setenv("SPORTS_NEWS_RABBITMQ_URL", url)
    monkeypatch.setattr(cli, "new_client", lambda: pytest.fail("no request is allowed"))
    assert cli.main(["check", "abola", "--clubs", str(CLUB_MAP)]) == 2
    output = capsys.readouterr()
    assert "the RabbitMQ URL is not valid" in output.err
    assert SECRET not in output.out + output.err


def test_the_connection_has_short_timeouts(monkeypatch: pytest.MonkeyPatch) -> None:
    used: list[pika.URLParameters] = []
    monkeypatch.setattr(rabbit.pika, "BlockingConnection", used.append)
    connect = connection_factory("amqps://user:p%40ss@host/%2f?heartbeat=0&socket_timeout=999")
    assert not used
    connect()
    parameters = used[0]
    assert (parameters.host, parameters.port, parameters.credentials.password) == (
        "host",
        5671,
        "p@ss",
    )
    assert (parameters.heartbeat, parameters.socket_timeout, parameters.stack_timeout) == (
        60,
        10,
        15,
    )
    assert (parameters.blocked_connection_timeout, parameters.connection_attempts) == (30, 1)


@pytest.mark.parametrize(
    ("command", "url", "expected"),
    [
        ("check", URL, RabbitPublisher),
        ("run", URL, RabbitPublisher),
        ("pages", URL, cli.JsonLinesPublisher),
        ("check", "", cli.JsonLinesPublisher),
    ],
)
def test_the_environment_chooses_the_publisher(
    command: str, url: str, expected: type, monkeypatch: pytest.MonkeyPatch
) -> None:
    closed: list[bool] = []
    monkeypatch.setenv("SPORTS_NEWS_RABBITMQ_URL", url)
    monkeypatch.setattr(RabbitPublisher, "close", lambda self: closed.append(True))
    with cli._publisher(command) as publisher:
        assert type(publisher) is expected
    assert closed == ([True] if expected is RabbitPublisher else [])
