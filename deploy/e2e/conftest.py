from collections.abc import Iterator

import pytest
from account import Account, sign_in_first_time
from app import DEPLOY, App, Reader, open_browser
from playwright.sync_api import Browser, BrowserContext, Page, Playwright, sync_playwright


@pytest.fixture(scope="session")
def app(tmp_path_factory: pytest.TempPathFactory) -> Iterator[App]:
    app = App(tmp_path_factory.mktemp("app"))
    app.remove()  # From a run that was stopped.
    try:
        app.start()
        yield app
    finally:
        logs = app.compose("logs", "--no-color", "--timestamps")
        (DEPLOY / "e2e-logs.txt").write_text(logs, "utf-8")
        app.remove()


@pytest.fixture(scope="session")
def playwright() -> Iterator[Playwright]:
    """One for all tests, because two at the same time do not work."""
    with sync_playwright() as playwright:
        yield playwright


@pytest.fixture(scope="session")
def browser(playwright: Playwright) -> Iterator[Browser]:
    browser = open_browser(playwright)
    yield browser
    browser.close()


def _new_context(browser: Browser) -> BrowserContext:
    context = browser.new_context(locale="pt-PT", timezone_id="Europe/Lisbon")
    context.set_default_timeout(20_000)
    return context


@pytest.fixture(scope="session")
def account(app: App) -> Account:
    return Account("leitor", app.add_user("leitor"))


@pytest.fixture(scope="session")
def reader(browser: Browser, account: Account) -> Reader:
    """Signs in one time for all tests. This is also the test of the first sign-in."""
    context = _new_context(browser)
    page = context.new_page()
    sign_in_first_time(page, account)
    page.close()
    return Reader(context)


@pytest.fixture
def page(reader: Reader) -> Iterator[Page]:
    page = reader.context.new_page()
    yield page
    page.close()


@pytest.fixture
def visitor(browser: Browser, app: App) -> Iterator[Page]:
    """Somebody who is not signed in."""
    context = _new_context(browser)
    yield context.new_page()
    context.close()


@pytest.fixture
def number(request: pytest.FixtureRequest) -> str:
    """A different name for the article of each test."""
    name: str = request.node.name
    return "".join(c if c.isalnum() else "-" for c in name).strip("-")
