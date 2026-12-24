import json
import re
from pathlib import Path

import pytest
from website import ABOLA, CLUBS, FIXED, LATEST, RECORD, SLOT, articles, make_certificate, page

NOW = 1_798_000_000.0


@pytest.mark.parametrize("host", [ABOLA, RECORD])
def test_each_list_has_news(host: str) -> None:
    for path in (LATEST[host], *CLUBS[host].values()):
        text = page(host, path, NOW)
        assert text and "<a href=" in text, path


@pytest.mark.parametrize("host", [ABOLA, RECORD])
def test_each_link_leads_to_an_article(host: str) -> None:
    text = page(host, LATEST[host], NOW) or ""
    links = re.findall(r'<a href="([^"]+)"', text)
    assert len(links) == len(articles(host, NOW))
    assert all("NewsArticle" in (page(host, link, NOW) or "") for link in links)


def test_new_article_every_five_minutes() -> None:
    before, after = articles(ABOLA, NOW), articles(ABOLA, NOW + SLOT)
    assert len(set(after) - set(before)) == 1
    assert after[0] not in before  # The newest is first.
    assert articles(ABOLA, NOW) == before  # Also after a restart.
    assert articles(RECORD, NOW) == articles(RECORD, NOW + SLOT)


def test_premium_article_says_so_and_has_no_real_text() -> None:
    (premium,) = [article for article in FIXED if not article.text]
    text = page(premium.host, premium.path, NOW) or ""
    data = json.loads(re.findall(r'ld\+json">(.*?)</script>', text)[0])
    assert data["isAccessibleForFree"] is False


@pytest.mark.parametrize(
    ("host", "path"),
    [(ABOLA, "/unknown"), (RECORD, FIXED[0].path), ("other.example", "/robots.txt"), ("", "/")],
)
def test_unknown_page_is_not_found(host: str, path: str) -> None:
    assert page(host, path, NOW) is None


def test_certificate_stays_the_same_after_a_restart(tmp_path: Path) -> None:
    make_certificate(tmp_path)
    first = (tmp_path / "cert.pem").read_bytes()
    make_certificate(tmp_path)
    assert (tmp_path / "cert.pem").read_bytes() == first
    assert (tmp_path / "key.pem").exists()
