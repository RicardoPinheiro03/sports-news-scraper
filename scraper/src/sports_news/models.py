"""Data that leaves the scraper."""

import re
from datetime import UTC, datetime
from typing import Annotated
from zoneinfo import ZoneInfo

from pydantic import AfterValidator, BaseModel, ConfigDict, Field, model_validator

LISBON = ZoneInfo("Europe/Lisbon")
_CONTROL = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f\ud800-\udfff]")


def _to_utc(value: datetime) -> datetime:
    """A time without an offset is Lisbon time."""
    if value.tzinfo is None:
        value = value.replace(tzinfo=LISBON)
    try:
        return value.astimezone(UTC)
    except OverflowError:
        raise ValueError("the time is out of range") from None


def remove_control_characters(text: str) -> str:
    """Also remove halves of a character, because they can't be written as UTF-8."""
    return _CONTROL.sub("", text)


def one_line(text: str) -> str:
    return " ".join(remove_control_characters(text).split())


UtcTime = Annotated[datetime, AfterValidator(_to_utc)]
Line = Annotated[str, AfterValidator(one_line), Field(min_length=1, max_length=1000)]


class Article(BaseModel):
    """One article, as the scraper read it. The normalizer cleans it later."""

    model_config = ConfigDict(frozen=True)

    newspaper: str
    website: str
    url: str
    title_raw: Line
    tags: tuple[str, ...]
    section: Line | None = None
    is_premium: bool | None = None
    published_at: UtcTime | None = None
    seen_at: UtcTime
    content_raw: str | None = None
    """HTML of the article part only. Untrusted: never show it before the normalizer cleans it."""

    @model_validator(mode="after")
    def _only_free_text(self) -> "Article":
        if self.content_raw is not None and self.is_premium is not False:
            raise ValueError("only a free article may have content")
        return self


class CheckReport(BaseModel):
    """The result of one check of a website."""

    website: str
    started_at: UtcTime
    ended_at: UtcTime
    found: int = 0
    new: int = 0
    failed: int = 0
    error: str | None = None
