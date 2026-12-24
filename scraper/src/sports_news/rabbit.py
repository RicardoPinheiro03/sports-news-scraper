"""Sends articles and check reports to RabbitMQ, as contracts/README.md says."""

from collections.abc import Callable
from contextlib import suppress
from urllib.parse import urlsplit

import pika
from pika.adapters.blocking_connection import BlockingChannel
from pika.exceptions import (
    AMQPConnectionError,
    ChannelClosed,
    ChannelWrongStateError,
    NackError,
    UnroutableError,
)

from sports_news.errors import BrokerUrlError, PublishError
from sports_news.models import Article, CheckReport

EXCHANGE = "news"
HEARTBEAT = 60
SOCKET_TIMEOUT = 10.0
CONNECT_TIMEOUT = 15.0
"""For the whole start of a connection, with TLS and login."""
BLOCKED_TIMEOUT = 30.0
"""RabbitMQ blocks publishers when its disk or memory is full."""
_CLOSED = (AMQPConnectionError, ChannelClosed, ChannelWrongStateError, OSError)

ConnectionFactory = Callable[[], pika.BlockingConnection]


def connection_factory(url: str) -> ConnectionFactory:
    """Check the address now, and connect later. No error shows the address."""
    try:
        parts = urlsplit(url)
        if parts.scheme not in ("amqp", "amqps") or not parts.hostname:
            raise ValueError
        parameters = pika.URLParameters(url)
    except Exception:
        # The text of the error can contain a part of the password.
        raise BrokerUrlError(
            "the RabbitMQ URL is not valid. It looks like amqp://user:password@host:5672/, "
            "with special characters percent-encoded"
        ) from None
    parameters.heartbeat = HEARTBEAT
    parameters.connection_attempts = 1
    parameters.socket_timeout = SOCKET_TIMEOUT
    parameters.stack_timeout = CONNECT_TIMEOUT
    parameters.blocked_connection_timeout = BLOCKED_TIMEOUT
    return lambda: pika.BlockingConnection(parameters)


class RabbitPublisher:
    """Keeps one connection, and opens it only when there is something to send.

    The scraper sleeps for minutes and sends no heartbeat in this time, so RabbitMQ can close
    the connection. A publish on a closed connection is therefore tried once more.
    """

    def __init__(self, connect: ConnectionFactory) -> None:
        self._connect = connect
        self._connection: pika.BlockingConnection | None = None
        self._channel: BlockingChannel | None = None

    def publish(self, article: Article) -> None:
        self._send(f"article.{article.website}", article.model_dump_json())

    def report(self, report: CheckReport) -> None:
        self._send(f"check.{report.website}", report.model_dump_json())

    def close(self) -> None:
        connection, self._connection, self._channel = self._connection, None, None
        if connection is None or not connection.is_open:
            return
        # A broken connection can fail here too, and it is not used again.
        with suppress(Exception):
            connection.close()

    def _send(self, routing_key: str, text: str) -> None:
        body = text.encode()
        try:
            try:
                self._send_once(routing_key, body)
            except _CLOSED:
                self.close()
                self._send_once(routing_key, body)
        except UnroutableError:
            raise PublishError(f"no queue receives {routing_key}") from None
        except NackError:
            raise PublishError(f"RabbitMQ refused {routing_key}") from None
        except Exception as error:
            self.close()
            # Only the type, because the text can name the user.
            raise PublishError(f"can't send to RabbitMQ: {type(error).__name__}") from None

    def _send_once(self, routing_key: str, body: bytes) -> None:
        """Return only when RabbitMQ has confirmed the message."""
        self._open_channel().basic_publish(
            EXCHANGE,
            routing_key,
            body,
            pika.BasicProperties(
                content_type="application/json", delivery_mode=pika.DeliveryMode.Persistent
            ),
            mandatory=True,
        )

    def _open_channel(self) -> BlockingChannel:
        if self._channel is None:
            self._connection = self._connect()
            channel = self._connection.channel()
            channel.confirm_delivery()
            channel.exchange_declare(EXCHANGE, exchange_type="topic", durable=True)
            self._channel = channel
        return self._channel
