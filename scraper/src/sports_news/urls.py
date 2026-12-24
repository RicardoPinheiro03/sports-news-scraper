"""Clean addresses, so that the same article always has the same address."""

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


def clean_url(url: str) -> str:
    """Lowercase the host and remove the fragment and the tracking parameters."""
    parts = urlsplit(absolute_url("", url))
    query = [
        (key, value)
        for key, value in parse_qsl(parts.query, keep_blank_values=True)
        if key.lower() not in _TRACKING and not key.lower().startswith("utm_")
    ]
    return urlunsplit(
        (parts.scheme.lower(), parts.netloc.lower(), parts.path, urlencode(query), "")
    )
