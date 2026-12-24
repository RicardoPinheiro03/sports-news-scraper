"""Clean addresses, so that the same article always has the same address."""

from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

# Record adds `ref`, with the place on the page where the link was.
_TRACKING = {"fbclid", "gclid", "ref"}


def clean_url(url: str) -> str:
    """Lowercase the host and remove the fragment and the tracking parameters."""
    parts = urlsplit(url.strip())
    query = [
        (key, value)
        for key, value in parse_qsl(parts.query, keep_blank_values=True)
        if key.lower() not in _TRACKING and not key.lower().startswith("utm_")
    ]
    return urlunsplit(
        (parts.scheme.lower(), parts.netloc.lower(), parts.path, urlencode(query), "")
    )
