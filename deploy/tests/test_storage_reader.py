import urllib.error
from email.message import Message
from typing import Any

import pytest
from storage_reader import make_reader


class Garage:
    """The admin API, without a server."""

    def __init__(self, import_status: int = 200) -> None:
        self.import_status = import_status
        self.calls: list[tuple[str, dict[str, Any] | None]] = []

    def __call__(self, method: str, path: str, body: dict[str, Any] | None) -> dict[str, str]:
        self.calls.append((path, body))
        if path == "/v2/ImportKey" and self.import_status != 200:
            raise urllib.error.HTTPError(path, self.import_status, "", Message(), None)
        return {"id": "bucket-7"}


@pytest.mark.parametrize("status", [200, 409], ids=["first start", "later start"])
def test_key_can_only_read(status: int) -> None:
    garage = Garage(status)
    make_reader(garage, "articles", "GK1", "secret")
    assert garage.calls[-1] == (
        "/v2/AllowBucketKey",
        {
            "bucketId": "bucket-7",
            "accessKeyId": "GK1",
            "permissions": {"read": True, "write": False, "owner": False},
        },
    )


def test_other_problem_stops_the_job() -> None:
    garage = Garage(403)
    with pytest.raises(urllib.error.HTTPError):
        make_reader(garage, "articles", "GK1", "secret")
    assert len(garage.calls) == 1
