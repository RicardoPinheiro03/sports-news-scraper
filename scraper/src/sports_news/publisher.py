"""Delivers articles to the next part of the system."""

from typing import Protocol, TextIO

from sports_news.errors import PublishError
from sports_news.models import Article


class Publisher(Protocol):
    def publish(self, article: Article) -> None:
        """Deliver one article. Return only when it is safe, or raise PublishError."""


class JsonLinesPublisher:
    """Writes one JSON object per line. RabbitMQ will take its place."""

    def __init__(self, stream: TextIO) -> None:
        self._stream = stream

    def publish(self, article: Article) -> None:
        try:
            self._stream.write(article.model_dump_json() + "\n")
            self._stream.flush()
        except OSError as error:
            raise PublishError(f"can't write the article: {error}") from error
