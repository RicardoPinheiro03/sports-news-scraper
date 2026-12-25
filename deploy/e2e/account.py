"""The sign-in pages of Keycloak, and an authenticator app for the 2FA codes."""

import hashlib
import hmac
import struct
import time
from dataclasses import dataclass, field

from app import APP_URL
from playwright.sync_api import Page, expect

STEP = 30


@dataclass
class Phone:
    """An authenticator app (TOTP, RFC 6238). It never gives the same code twice."""

    secret: str
    used: set[int] = field(default_factory=set)

    def next_code(self) -> str:
        """Keycloak also accepts the code after the current one, so waiting is seldom."""
        while True:
            now = int(time.time()) // STEP
            for step in (now, now + 1):
                if step not in self.used:
                    self.used.add(step)
                    return self.code(step)
            time.sleep(0.5)

    def code(self, step: int) -> str:
        digest = hmac.new(self.secret.encode(), struct.pack(">Q", step), hashlib.sha1).digest()
        offset = digest[-1] & 0xF
        number: int = struct.unpack(">I", digest[offset : offset + 4])[0] & 0x7FFFFFFF
        return f"{number % 1_000_000:06d}"


@dataclass
class Account:
    name: str
    password: str
    phone: Phone | None = None
    app_url: str = APP_URL


def enter_password(page: Page, account: Account, password: str | None = None) -> None:
    page.goto(account.app_url)
    page.get_by_role("link", name="Entrar").click()
    page.locator("#username").fill(account.name)
    page.locator("#password").fill(password or account.password)
    page.locator("#kc-login").click()


def expect_signed_in(page: Page, account: Account) -> None:
    expect(page).to_have_url(account.app_url + "/")
    expect(page.get_by_role("banner")).to_contain_text(account.name)


def sign_in_first_time(page: Page, account: Account) -> None:
    """Set up the authenticator app, choose a new password and save the recovery codes."""
    enter_password(page, account)
    account.phone = Phone(page.locator("#totpSecret").input_value())
    page.locator("#totp").fill(account.phone.next_code())
    page.locator("#saveTOTPBtn").click()
    account.password = f"new-{account.password}"
    page.locator("#password-new").fill(account.password)
    page.locator("#password-confirm").fill(account.password)
    page.locator("#kc-passwd-update-form [type=submit]").first.click()
    page.locator("#kcRecoveryCodesConfirmationCheck").check()
    page.locator("#saveRecoveryAuthnCodesBtn").click()
    expect_signed_in(page, account)


def sign_in(page: Page, account: Account) -> None:
    assert account.phone, "the first sign-in must come first"
    enter_password(page, account)
    page.locator("#otp").fill(account.phone.next_code())
    page.locator("#kc-login").click()
    expect_signed_in(page, account)
