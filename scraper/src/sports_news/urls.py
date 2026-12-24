"""Clean addresses, so that the same article always has the same address."""

from collections.abc import Collection
from urllib.parse import parse_qsl, unquote, urlencode, urljoin, urlsplit, urlunsplit

import httpx

from sports_news.errors import ForbiddenUrlError

# Record adds `ref`, with the place on the page where the link was.
_TRACKING = {"fbclid", "gclid", "ref"}


def absolute_url(base: str, link: str) -> str:
    """The address as it will be sent: complete, and without parts such as `/../`.

    Check only this form. If not, a check and the request can see two different addresses.
    """
    try:
        url = str(httpx.URL(urljoin(base, link.strip())))
        path = urlsplit(url).path
    except (ValueError, httpx.InvalidURL):
        raise ForbiddenUrlError(f"unreadable link on {base}") from None
    if {".", ".."} & set(unquote(path).split("/")):
        raise ForbiddenUrlError(f"hidden dots in a link on {base}")
    return url


def clean_url(url: str, hosts: Collection[str] = ()) -> str:
    """Remove the fragment, the tracking parameters and the final slash.

    `hosts` are the hosts of one website. The clean address uses the one with `www.`.
    """
    parts = urlsplit(absolute_url("", url))
    host = parts.netloc.lower()
    if host in hosts and f"www.{host}" in hosts:
        host = f"www.{host}"
    query = [
        (key, value)
        for key, value in parse_qsl(parts.query, keep_blank_values=True)
        if key.lower() not in _TRACKING and not key.lower().startswith("utm_")
    ]
    path = parts.path.rstrip("/") or "/"
    return urlunsplit((parts.scheme.lower(), host, path, urlencode(query), ""))
