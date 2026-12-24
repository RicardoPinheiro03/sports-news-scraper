import { expect, test, type Page } from '@playwright/test';

const scrollY = (page: Page) => page.evaluate(() => Math.round(window.scrollY));
const rows = (page: Page) => page.getByRole('article');

/** Loads all news and opens the last free article, which is on the second page. */
async function openLast(page: Page) {
  await page.goto('/');
  await page.getByRole('button', { name: 'Mostrar mais' }).click();
  await expect(rows(page)).toHaveCount(16);
  const link = page.locator('h3 a[href^="/artigo/"]').last();
  await link.scrollIntoViewIfNeeded();
  const before = await scrollY(page);
  expect(before).toBeGreaterThan(200);
  await link.click();
  await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
  expect(await scrollY(page)).toBe(0);
  return { link, before };
}

for (const [name, back] of [
  ['the back button', (page: Page) => page.goBack()],
  ['the link', (page: Page) => page.getByRole('link', { name: 'Voltar às notícias' }).click()],
] as const) {
  test(`finds the place in the feed again with ${name}`, async ({ page }) => {
    const { link, before } = await openLast(page);
    await back(page);
    await expect(page).toHaveURL('/');
    await expect(rows(page)).toHaveCount(16);
    await expect(link).toBeFocused();
    await expect(link).toBeInViewport();
    expect(await scrollY(page)).toBe(before);
    expect(await page.evaluate(() => localStorage.length + sessionStorage.length)).toBe(0);
  });
}

test('starts at the top with fresh news after a choice in the menu', async ({ page }) => {
  await openLast(page);
  await page.getByRole('link', { name: 'Todas', exact: true }).click();
  await expect(rows(page)).toHaveCount(10);
  expect(await scrollY(page)).toBe(0);
});

test('starts at the top with fresh news after a reload', async ({ page }) => {
  const { link } = await openLast(page);
  await page.goBack();
  await expect(link).toBeFocused();
  await page.reload();
  await expect(rows(page)).toHaveCount(10);
  expect(await scrollY(page)).toBe(0);
});
