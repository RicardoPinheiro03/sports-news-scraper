"""Errors raised by the scraper."""


class ScraperError(Exception):
    """Base class for all errors of this project."""


class UnknownSourceError(ScraperError):
    """The website or the club is not in the registry."""


class ClubMapError(ScraperError):
    """The club map file is missing or has a mistake."""


class BrokerUrlError(ScraperError):
    """The address of RabbitMQ is not valid."""


class SourceNotApprovedError(ScraperError):
    """The owner has not approved this website in docs/SOURCES.md."""


class FetchError(ScraperError):
    """A page could not be read."""


class TemporaryError(FetchError):
    """The website did not answer well after all tries. It can work again later."""


class RobotsError(FetchError):
    """robots.txt could not be read, so we don't know what the website allows. Try again later."""


class ForbiddenUrlError(FetchError):
    """The address is outside the approved hosts, not HTTPS, or closed by robots.txt."""


class BlockedError(FetchError):
    """The website refuses the scraper (401 or 403)."""


class RateLimitedError(FetchError):
    """The website answered "too many requests" (429)."""

    def __init__(self, message: str, retry_after: float | None) -> None:
        super().__init__(message)
        self.retry_after = retry_after


class LayoutError(ScraperError):
    """A page does not have the expected content. Its layout has probably changed."""


class PublishError(ScraperError):
    """A message could not be delivered."""
