import AxeBuilder from '@axe-core/playwright';
import { expect, test, type Page } from '@playwright/test';

// The browser answers in place of the backend and of Keycloak.
const LOGOUT = 'https://id.example/logout';
const LONG_NAME = 'Maria Francisca de Albuquerque e Vasconcelos '.repeat(3).trim();

async function fakeBackend(page: Page, name: string | null) {
  await page.route('**/api/**', (route) => route.fulfill({ status: 404 }));
  await page.route('**/api/v1/articles*', (route) =>
    route.fulfill({ json: { articles: [], nextCursor: null } }),
  );
  await page.route('**/api/v1/me', (route) =>
    name === null
      ? route.fulfill({ status: 401 })
      : route.fulfill({ json: { name }, headers: { 'Set-Cookie': 'XSRF-TOKEN=abc-1; Path=/' } }),
  );
  await page.route(`${LOGOUT}*`, (route) =>
    route.fulfill({ contentType: 'text/html', body: '<h1>Keycloak</h1>' }),
  );
}

const signOutButton = (page: Page) => page.getByRole('button', { name: 'Sair' });
const notice = (page: Page) => page.getByRole('banner').getByRole('status');

test('signs out with the token of the cookie, and opens Keycloak', async ({ page }) => {
  await fakeBackend(page, 'Ana Silva');
  const tokens: (string | undefined)[] = [];
  await page.route('**/api/v1/sign-out', async (route) => {
    expect(route.request().method()).toBe('POST');
    tokens.push(route.request().headers()['x-xsrf-token']);
    await route.fulfill({ json: { redirectTo: LOGOUT } });
  });
  await page.goto('/');
  await expect(page.getByRole('banner')).toContainText('Ana Silva');
  await expect(page.getByRole('link', { name: 'Entrar' })).toHaveCount(0);
  expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  await signOutButton(page).dblclick();
  await expect(page).toHaveURL(LOGOUT);
  expect(tokens).toEqual(['abc-1']);
});

test('shows "Entrar" to a user who is not signed in', async ({ page }) => {
  await fakeBackend(page, null);
  await page.goto('/');
  await expect(page.getByRole('link', { name: 'Entrar' })).toHaveAttribute(
    'href',
    '/oauth2/authorization/keycloak',
  );
  await expect(signOutButton(page)).toHaveCount(0);
});

test('does not show "Entrar" or move the page before the answer', async ({ page }) => {
  await fakeBackend(page, 'Ana');
  let answer: () => void = () => undefined;
  const wait = new Promise<void>((resolve) => (answer = resolve));
  await page.route('**/api/v1/me', async (route) => {
    await wait;
    await route.fulfill({ json: { name: 'Ana' } });
  });
  await page.goto('/');
  await expect(page.getByText('Ainda não há notícias aqui')).toBeVisible();
  await expect(page.getByText('Entrar', { exact: true })).toBeHidden();
  const header = page.getByRole('banner');
  const before = await header.boundingBox();
  answer();
  await expect(signOutButton(page)).toBeVisible();
  expect(await header.boundingBox()).toEqual(before);
});

test('says that the sign-out failed, and works on the next try', async ({ page }) => {
  await fakeBackend(page, 'Ana');
  let tries = 0;
  await page.route('**/api/v1/sign-out', (route) =>
    route.fulfill(++tries === 1 ? { status: 503 } : { json: { redirectTo: LOGOUT } }),
  );
  await page.goto('/');
  await signOutButton(page).focus();
  await page.keyboard.press('Enter');
  await expect(notice(page)).toHaveText('Não foi possível sair. Tenta de novo.');
  await expect(signOutButton(page)).toBeFocused();
  await page.keyboard.press('Enter');
  await expect(page).toHaveURL(LOGOUT);
});

test('never opens an unsafe address after the sign-out', async ({ page }) => {
  await fakeBackend(page, 'Ana');
  await page.route('**/api/v1/sign-out', (route) =>
    route.fulfill({ json: { redirectTo: 'http://id.example/logout' } }),
  );
  await page.goto('/');
  await signOutButton(page).click();
  await expect(notice(page)).toHaveText('Não foi possível sair. Tenta de novo.');
  await expect(page).toHaveURL('/');
});

test('shows a failed sign-in once, and keeps the filter', async ({ page }) => {
  await fakeBackend(page, null);
  await page.goto('/?signin=failed&clube=porto');
  await expect(notice(page)).toHaveText('Não foi possível entrar. Tenta de novo.');
  await expect(page).toHaveURL('/?clube=porto');
  await page.reload();
  await expect(page.getByRole('link', { name: 'Entrar' })).toBeVisible();
  await expect(notice(page)).toBeEmpty();
});

for (const width of [320, 390, 768, 1440]) {
  test(`shortens a long name on a screen that is ${width}px wide`, async ({ page }) => {
    await page.setViewportSize({ width, height: 700 });
    await fakeBackend(page, LONG_NAME);
    await page.goto('/');
    await expect(signOutButton(page)).toBeInViewport({ ratio: 1 });
    const name = page.getByText(LONG_NAME);
    const box = await name.boundingBox();
    // Some letters must fit, on one line.
    expect(box?.width).toBeGreaterThan(60);
    expect(box?.height).toBeLessThan(30);
    expect(await name.evaluate((element) => element.scrollWidth > element.clientWidth)).toBe(true);
    expect((await page.getByRole('banner').boundingBox())?.height).toBe(64);
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(overflow).toBe(0);
  });
}

for (const colorScheme of ['light', 'dark'] as const) {
  test(`has no accessibility problems when signed in, in ${colorScheme} mode`, async ({ page }) => {
    await page.emulateMedia({ colorScheme });
    await fakeBackend(page, 'Ana Silva');
    await page.goto('/?signin=failed');
    await expect(signOutButton(page)).toBeVisible();
    expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);
  });
}
