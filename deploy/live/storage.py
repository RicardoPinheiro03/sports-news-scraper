"""Reads one object from the article storage. Only the Python library, no S3 package."""

import hashlib
import hmac
import urllib.request
from datetime import UTC, datetime
from urllib.parse import urlsplit

REGION = "garage"
EMPTY = hashlib.sha256(b"").hexdigest()


def sign(url: str, key: str, secret: str, now: datetime) -> dict[str, str]:
    """The headers of a GET request, signed as in AWS Signature Version 4."""
    parts = urlsplit(url)
    time = now.strftime("%Y%m%dT%H%M%SZ")
    headers = {"host": parts.netloc, "x-amz-content-sha256": EMPTY, "x-amz-date": time}
    names = ";".join(headers)
    lines = "".join(f"{name}:{value}\n" for name, value in headers.items())
    request = "\n".join(["GET", parts.path, "", lines, names, EMPTY])
    scope = f"{time[:8]}/{REGION}/s3/aws4_request"
    text = f"AWS4-HMAC-SHA256\n{time}\n{scope}\n{hashlib.sha256(request.encode()).hexdigest()}"
    signature = f"AWS4{secret}".encode()
    for part in [*scope.split("/"), text]:
        signature = hmac.new(signature, part.encode(), hashlib.sha256).digest()
    headers["authorization"] = (
        f"AWS4-HMAC-SHA256 Credential={key}/{scope}, SignedHeaders={names}, "
        f"Signature={signature.hex()}"
    )
    return headers


def read_object(url: str, key: str, secret: str) -> bytes:
    headers = sign(url, key, secret, datetime.now(UTC))
    request = urllib.request.Request(url, headers=headers)  # noqa: S310 - our own storage
    with urllib.request.urlopen(request, timeout=30) as answer:  # noqa: S310
        body: bytes = answer.read()
        return body
