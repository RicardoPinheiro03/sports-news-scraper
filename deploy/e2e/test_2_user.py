"""What a user sees and does in the browser."""

import re

import pytest
from account import Account, enter_password, sign_in
from app import APP_URL, SIGN_IN_URL, Reader
from playwright.sync_api import Page, expect
from test_1_news import DERBY, PREMIUM


@pytest.mark.parametrize("width", [390, 1280], ids=["phone", "computer"])
def test_user_reads_an_article(reader: Reader, page: Page, width: int) -> None:
    reader.wait_for_title(DERBY, seconds=180)
    problems: list[str] = []
    page.on("console", lambda m: problems.append(m.text) if m.type == "error" else None)
    page.on("pageerror", lambda error: problems.append(str(error)))
    page.set_viewport_size({"width": width, "height": 844})
    page.goto(APP_URL)
    page.get_by_role("link", name="FC Porto").click()
    expect(page.get_by_role("link", name=DERBY)).to_be_visible()
    expect(page.get_by_role("link", name=PREMIUM)).to_have_count(0)  # It is about Sporting.
    page.get_by_role("link", name=DERBY).click()
    expect(page.get_by_role("heading", level=1)).to_have_text(DERBY)
    expect(page.locator("blockquote")).to_have_text("Foi um jogo que nunca existiu.")
    expect(page.locator("body")).not_to_contain_text("Publicidade inventada")
    expect(page).to_have_title(re.compile(re.escape(DERBY)))  # The hidden script did not run.
    page.reload()
    expect(page.get_by_role("heading", level=1)).to_have_text(DERBY)
    assert problems == []


def test_premium_article_opens_on_the_newspaper_website(reader: Reader, page: Page) -> None:
    reader.wait_for_title(PREMIUM, seconds=180)
    page.goto(APP_URL)
    expect(page.get_by_role("link", name=PREMIUM)).to_have_attribute(
        "href", "https://www.abola.pt/noticias/entrevista-premium-1002"
    )


def test_visitor_sees_no_news(visitor: Page) -> None:
    visitor.goto(APP_URL)
    expect(visitor.get_by_text("Para ver as notícias, carrega em Entrar")).to_be_visible()
    for path in ("articles", "articles/1", "articles/live", "clubs", "leagues", "websites", "me"):
        assert visitor.request.get(f"{APP_URL}/api/v1/{path}").status == 401, path


def test_wrong_password_and_wrong_code_are_refused(
    reader: Reader, account: Account, visitor: Page
) -> None:
    enter_password(visitor, account, "not-the-password")
    expect(visitor.get_by_text("palavra-passe inválida")).to_be_visible()
    assert visitor.url.startswith(SIGN_IN_URL)
    # Keycloak blocks an account after two mistakes in one second.
    visitor.wait_for_timeout(1500)
    enter_password(visitor, account)
    assert account.phone
    visitor.locator("#otp").fill(account.phone.code(1))
    visitor.locator("#kc-login").click()
    expect(visitor.get_by_text("Código de uso único inválido")).to_be_visible()
    assert visitor.request.get(f"{APP_URL}/api/v1/me").status == 401


def test_after_a_sign_out_everything_is_asked_again(
    reader: Reader, account: Account, visitor: Page
) -> None:
    sign_in(visitor, account)
    visitor.get_by_role("button", name="Sair").click()
    expect(visitor.get_by_role("link", name="Entrar")).to_be_visible()
    assert visitor.request.get(f"{APP_URL}/api/v1/me").status == 401
    visitor.get_by_role("link", name="Entrar").click()
    expect(visitor.locator("#password")).to_be_visible()
    assert reader.status("/api/v1/me") == 200  # The other browser is still signed in.
