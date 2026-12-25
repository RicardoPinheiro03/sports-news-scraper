"""The public mode: open to the internet, with HTTPS.

The names of these tests do not exist, so the browser and curl get the way to them here. Caddy makes
the certificates itself. In real life, they come from Let's Encrypt.
"""

import os
import subprocess
from collections.abc import Iterator

import pytest
from account import Account, sign_in_first_time
from app import DEPLOY, App, news, open_browser, wait_for
from playwright.sync_api import Browser, BrowserContext, Playwright, expect

APP = "https://news.test"
SIGN_IN = "https://sign-in.test"
ADMIN = "http://localhost:18280"
WAYS = {"443": "18443", "80": "18081"}
REALM = "/realms/sports-news"


@pytest.fixture(scope="module")
def public(tmp_path_factory: pytest.TempPathFactory) -> Iterator[App]:
    app = App(tmp_path_factory.mktemp("public"), public=True)
    app.remove()
    try:
        app.start()
        yield app
    finally:
        print(app.compose("logs", "--no-color", "--tail", "200", "web", "keycloak", "backend"))
        app.remove()


@pytest.fixture
def internet(public: App, playwright: Playwright) -> Iterator[BrowserContext]:
    """A browser somewhere on the internet."""
    names = ",".join(
        f"MAP {name}.test:{port} 127.0.0.1:{way}"
        for name in ("news", "sign-in")
        for port, way in WAYS.items()
    )
    browser = open_browser(playwright, f"--host-resolver-rules={names}", "--no-proxy-server")
    context = browser.new_context(locale="pt-PT", ignore_https_errors=True)
    context.set_default_timeout(20_000)
    yield context
    browser.close()


def _curl(address: str, *options: str) -> str:
    """Give the status and the headers. The path is sent as it is written here."""
    ways: list[str] = []
    for port, way in WAYS.items():
        ways += ["--connect-to", f":{port}:127.0.0.1:{way}"]
    done = subprocess.run(
        ["curl", "-sk", "--noproxy", "*", "--path-as-is", "-D", "-", "-o", os.devnull,
         "--max-time", "20", *ways, *options, address],
        capture_output=True, encoding="utf-8", check=False,
    )  # fmt: skip
    assert done.returncode == 0, f"{address}: curl ended with {done.returncode}"
    return done.stdout


def _status(address: str, *options: str) -> int:
    return int(_curl(address, *options).split()[1])


def test_user_signs_in_and_reads_over_https(public: App, internet: BrowserContext) -> None:
    account = Account("publico", public.add_user("publico"), app_url=APP)
    page = internet.new_page()
    sign_in_first_time(page, account)
    session = next(c for c in internet.cookies(APP) if c["name"] == "__Host-SESSION")
    assert session["secure"] and session["httpOnly"]
    answer = page.evaluate("fetch('/api/v1/articles').then(answer => answer.status)")
    assert answer == 200
    page.get_by_role("button", name="Sair").click()
    expect(page.get_by_role("link", name="Entrar")).to_be_visible()


def test_http_leads_to_https(public: App) -> None:
    for name in ("news.test", "sign-in.test"):
        answer = _curl(f"http://{name}/artigo/1")
        assert answer.split()[1] == "308"
        assert f"location: https://{name}/artigo/1\n" in answer.lower().replace("\r", "")
        assert "strict-transport-security: max-age=31536000" in _curl(f"https://{name}/").lower()


def test_sign_in_name_shows_only_the_sign_in(public: App) -> None:
    assert _status(f"{SIGN_IN}{REALM}/protocol/openid-connect/certs") == 200
    closed = [
        "/", "/admin", "/admin/", "/admin/master/console/", "/ADMIN/",
        "/admin/realms/sports-news/users",
        "/realms/master", "/realms/master/protocol/openid-connect/token", "/realms/MASTER",
        "/realms/sports-news-2", "/metrics", "/health", "//admin/", "/js/keycloak.js",
        f"{REALM}/../master", f"{REALM}/..;/master", f"{REALM}/;/../master", f"{REALM};x/../master",
        f"{REALM}/%2e%2e/master", f"{REALM}/..%2fmaster", f"{REALM}/%252e%252e/master",
        f"{REALM}/..%5cmaster", "/resources/../admin/", "/resources/%2e%2e/realms/master",
        "/resources/..;/admin/", "/resources//../admin/", "/%61dmin/", "/realms/%6daster",
        f"{REALM}/clients-registrations/openid-connect", f"{REALM}/protocol/saml/descriptor",
        f"{REALM}/protocol/openid-connect/auth/device", f"{REALM}/authz/protection/permission",
    ]  # fmt: skip
    assert {path: _status(SIGN_IN + path) for path in closed} == dict.fromkeys(closed, 404)


def test_nobody_changes_to_a_protocol_that_goes_past_the_list(public: App) -> None:
    upgrade = ["--http1.1", "-H", "Connection: Upgrade, HTTP2-Settings", "-H", "Upgrade: h2c",
               "-H", "HTTP2-Settings: AAMAAABkAAQCAAAAAAIAAAAA"]  # fmt: skip
    assert _status(f"{SIGN_IN}{REALM}/protocol/openid-connect/certs", *upgrade) == 200


def test_headers_of_a_stranger_change_no_address(public: App) -> None:
    lies = ["-H", "X-Forwarded-Host: evil.test", "-H", "X-Forwarded-Proto: http",
            "-H", "Forwarded: host=evil.test;proto=http"]  # fmt: skip
    answer = _curl(f"{APP}/oauth2/authorization/keycloak", *lies)
    assert f"location: {SIGN_IN}{REALM}/protocol/openid-connect/auth?" in answer.lower()
    assert "evil" not in answer


def test_owner_reaches_the_admin_pages_on_the_server(public: App, browser: Browser) -> None:
    for _ in range(2):  # A second run changes nothing.
        assert f"{ADMIN}/admin/" in public.run(DEPLOY / "admin-address.sh")
    password = public.compose("exec", "-T", "keycloak", "printenv", "KC_BOOTSTRAP_ADMIN_PASSWORD")
    page = browser.new_page()
    page.goto(f"{ADMIN}/admin/")
    page.locator("#username").fill("admin")
    page.locator("#password").fill(password.strip())
    page.locator("#kc-login").click()
    expect(page.get_by_test_id("nav-item-realms").first).to_be_visible(timeout=30_000)
    page.close()


def test_certificates_stay_after_a_restart(public: App) -> None:
    def fingerprint() -> str:
        return public.compose(
            "exec",
            "-T",
            "web",
            "sh",
            "-c",
            "cat $(find /certificates -name news.test.crt) | sha256sum",
        )

    before = wait_for("the certificate", fingerprint)
    public.compose("up", "--detach", "--wait", "--no-build", "--no-deps", "--force-recreate", "web")
    assert fingerprint() == before
    assert _status(APP) == 200


def test_everybody_reads_the_news_only_while_it_is_open(
    public: App, internet: BrowserContext
) -> None:
    article = news("aberta")
    public.publish(article)
    page = internet.new_page()

    public.open_news(everybody=True)
    title = page.get_by_role("link", name=str(article["title_raw"]))

    def shown() -> bool:
        page.goto(APP)
        expect(page.locator('.feed[aria-busy="false"]')).to_be_visible()
        return title.count() > 0

    wait_for("the news for a visitor", shown)
    title.click()
    expect(page.get_by_text("Texto de teste aberta.")).to_be_visible()
    assert _status(f"{APP}/api/v1/me") == 401

    public.open_news(everybody=False)
    assert _status(f"{APP}/api/v1/articles") == 401
    page.goto(APP)
    expect(page.get_by_text("carrega em Entrar")).to_be_visible()
