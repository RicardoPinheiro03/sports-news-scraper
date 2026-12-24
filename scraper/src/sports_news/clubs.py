"""Reads the club map: a file that the owner edits, outside the container image."""

import re
import tomllib
from collections.abc import Mapping
from pathlib import Path
from urllib.parse import urlsplit

from sports_news.errors import ClubMapError
from sports_news.sources import Source


class ClubMap:
    """The clubs of one website. A change in the file is used at the next check."""

    def __init__(self, path: Path, source: Source) -> None:
        self._path = path
        self._source = source

    def read(self) -> Mapping[str, str]:
        """Club -> address of its news page."""
        try:
            data = tomllib.loads(self._path.read_text("utf-8"))
        except OSError as error:
            raise ClubMapError(f"can't read {self._path}: {error.strerror}") from error
        except ValueError as error:  # Wrong TOML, or not UTF-8.
            raise ClubMapError(f"{self._path} has a mistake: {error}") from error
        clubs = data.get(self._source.name)
        if not isinstance(clubs, dict) or not clubs:
            raise ClubMapError(f"{self._path} has no clubs for {self._source.name}")
        for club, url in clubs.items():
            self._check(club, url)
        return clubs

    def _check(self, club: str, url: object) -> None:
        if not re.fullmatch(r"[a-z0-9]+(-[a-z0-9]+)*", club):
            raise ClubMapError(f"use only small letters, numbers and '-' in the name {club!r}")
        try:
            parts = urlsplit(url if isinstance(url, str) else "")
        except ValueError:
            parts = urlsplit("")
        if parts.scheme != "https" or parts.netloc not in self._source.hosts:
            raise ClubMapError(f"{club} needs an https address on {self._source.newspaper}")
        if not parts.path.strip("/"):
            raise ClubMapError(f"{club} needs the address of its own page")
