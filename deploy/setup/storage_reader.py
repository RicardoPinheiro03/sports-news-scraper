"""Makes a key for the article storage that can only read. The backend uses it."""

import json
import os
import urllib.error
import urllib.request
from collections.abc import Callable, Mapping
from typing import Any

Call = Callable[[str, str, dict[str, Any] | None], Any]
CONFLICT = 409


def api(url: str, token: str) -> Call:
    """The admin API of Garage."""

    def call(method: str, path: str, body: dict[str, Any] | None) -> Any:  # noqa: ANN401 - JSON
        request = urllib.request.Request(  # noqa: S310 - the address is our own setting
            url + path,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"},
            method=method,
        )
        with urllib.request.urlopen(request, timeout=10) as answer:  # noqa: S310
            return json.load(answer)

    return call


def make_reader(call: Call, bucket: str, key: str, secret: str) -> None:
    try:
        new_key = {"name": "backend", "accessKeyId": key, "secretAccessKey": secret}
        call("POST", "/v2/ImportKey", new_key)
    except urllib.error.HTTPError as error:
        if error.code != CONFLICT:  # The key is there after the first start.
            raise
    bucket_id = call("GET", f"/v2/GetBucketInfo?globalAlias={bucket}", None)["id"]
    permissions = {"read": True, "write": False, "owner": False}
    rights = {"bucketId": bucket_id, "accessKeyId": key, "permissions": permissions}
    call("POST", "/v2/AllowBucketKey", rights)


def main(environ: Mapping[str, str]) -> None:
    make_reader(
        api(environ["GARAGE_ADMIN_URL"], environ["GARAGE_ADMIN_TOKEN"]),
        environ["STORAGE_BUCKET"],
        environ["STORAGE_READ_KEY"],
        environ["STORAGE_READ_SECRET"],
    )
    print("the read-only key is ready")


if __name__ == "__main__":
    main(os.environ)
