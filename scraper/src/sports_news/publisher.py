"""Delivers articles and check reports to the next part of the system."""

from typing import Protocol, TextIO

from sports_news.errors import PublishError
from sports_news.models import Article, CheckReport


class Publisher(Protocol):
    def publish(self, article: Article) -> None:
        """Deliver one article. Return only when it is safe.

        Raise PublishError when no article can be delivered now. The scraper then stops the check
        and sends this article again later. Any other error means that this article is bad.
        """

    def report(self, report: CheckReport) -> None:
        """Deliver the result of one check. An error here does not stop the scraper."""


class JsonLinesPublisher:
    """Writes one JSON object per line. Used when there is no RabbitMQ."""

    def __init__(self, stream: TextIO) -> None:
        self._stream = stream

    def publish(self, article: Article) -> None:
        try:
            self._stream.write(article.model_dump_json() + "\n")
            self._stream.flush()
        except OSError as error:
            raise PublishError(f"can't write the article: {error}") from error

    def report(self, report: CheckReport) -> None:
        """Nothing to do, because the log already shows the report."""
