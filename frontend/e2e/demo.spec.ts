import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';

test('filters the feed, and the back button returns to all news', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('article')).toHaveCount(10);
  await page.getByRole('link', { name: 'Sporting', exact: true }).click();
  await expect(page).toHaveURL('/?clube=sporting');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Sporting');
  await page.getByRole('link', { name: 'Liga Europa', exact: true }).click();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Liga Europa');
  await page.goBack();
  await page.goBack();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Todas as notícias');
});

test('shows the name of a club that is not in the menu', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('article').getByText('Braga', { exact: true })).toBeVisible();
});

test('shows more news', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('button', { name: 'Mostrar mais' }).click();
  await expect(page.getByRole('article')).toHaveCount(16);
  await expect(page.getByRole('button', { name: 'Mostrar mais' })).toBeHidden();
});

test('answers a press on the login button, also after scrolling', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('article').last().scrollIntoViewIfNeeded();
  await page.getByRole('button', { name: 'Entrar' }).click();
  await expect(page.getByText('Ainda não é possível entrar.')).toBeInViewport();
});

for (const width of [320, 390, 768, 1024, 1440]) {
  test(`fits a screen that is ${width}px wide`, async ({ page }) => {
    await page.setViewportSize({ width, height: 800 });
    await page.goto('/');
    await expect(page.getByRole('article').first()).toBeInViewport();
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(overflow).toBe(0);
  });
}

for (const colorScheme of ['light', 'dark'] as const) {
  test(`has no accessibility problems in ${colorScheme} mode`, async ({ page }) => {
    await page.emulateMedia({ colorScheme });
    await page.goto('/?clube=benfica');
    await expect(page.getByRole('article').first()).toBeVisible();
    expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);
  });
}

test('sends no request to a backend', async ({ page }) => {
  const requests: string[] = [];
  page.on('request', (request) => requests.push(new URL(request.url()).pathname));
  await page.goto('/');
  await expect(page.getByRole('article')).toHaveCount(10);
  await page.getByRole('button', { name: 'Entrar' }).click();
  await expect(page.getByText('Ainda não é possível entrar.')).toBeVisible();
  expect(requests.filter((path) => /^\/(api|oauth2)\//.test(path))).toEqual([]);
});
