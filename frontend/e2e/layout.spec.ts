import { expect, test, type Page } from '@playwright/test';

// The width of the focus outline plus its distance from the link.
const OUTLINE = 5;

const headerBottom = (page: Page) =>
  page.locator('header').evaluate((header) => header.getBoundingClientRect().bottom);

for (const [width, height] of [
  [320, 700],
  [390, 700],
  [1280, 500],
] as const) {
  test(`keeps a focused article below the header at ${width}x${height}`, async ({ page }) => {
    await page.setViewportSize({ width, height });
    await page.goto('/');
    await page.getByRole('button', { name: 'Entrar' }).click();
    await expect(page.getByText('Ainda não é possível entrar.')).toBeVisible();
    await page.getByRole('button', { name: 'Mostrar mais' }).focus();
    const links = page.getByRole('article').getByRole('link');
    for (let index = (await links.count()) - 1; index >= 0; index--) {
      await page.keyboard.press('Shift+Tab');
      await expect(links.nth(index)).toBeFocused();
      const top = (await links.nth(index).boundingBox())?.y ?? 0;
      expect(top - OUTLINE).toBeGreaterThanOrEqual(await headerBottom(page));
    }
  });
}

for (const [width, height] of [
  [390, 700],
  [1280, 500],
] as const) {
  test(`does not move the page for a focus in the header at ${width}x${height}`, async ({
    page,
  }) => {
    await page.setViewportSize({ width, height });
    await page.goto('/');
    await expect(page.getByRole('article')).toHaveCount(10);
    await page.evaluate(() => window.scrollTo(0, 500));
    await page.getByRole('button', { name: 'Entrar' }).focus();
    expect(await page.evaluate(() => window.scrollY)).toBe(500);
  });
}

for (const [width, height] of [
  [844, 390],
  [1280, 500],
] as const) {
  test(`reaches the whole side menu at ${width}x${height}`, async ({ page }) => {
    await page.setViewportSize({ width, height });
    await page.goto('/');
    await expect(page.getByRole('article')).toHaveCount(10);
    await page.evaluate(() => window.scrollTo(0, 300));
    const menu = page.getByRole('navigation');
    const last = menu.getByRole('link').last();
    await last.focus();
    await expect(last).toBeInViewport({ ratio: 1 });
    // The menu scrolls, not the page.
    expect(await page.evaluate(() => window.scrollY)).toBe(300);

    const outer = await menu.boundingBox();
    const inner = await last.boundingBox();
    if (!outer || !inner) throw new Error('The menu is not on the page');
    expect(outer.y + outer.height).toBeLessThanOrEqual(height);
    expect(inner.x - OUTLINE).toBeGreaterThanOrEqual(outer.x);
    expect(inner.x + inner.width + OUTLINE).toBeLessThanOrEqual(outer.x + outer.width);
    expect(inner.y + inner.height + OUTLINE).toBeLessThanOrEqual(outer.y + outer.height);
  });
}

test('keeps the time off the title with a large font', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 700 });
  await page.goto('/');
  await expect(page.getByRole('article')).toHaveCount(10);
  await page.evaluate(() => (document.documentElement.style.fontSize = '200%'));
  const gap = await page
    .getByRole('article')
    .first()
    .evaluate((row) => {
      const time = row.querySelector('time');
      const heading = row.querySelector('h3');
      if (!time || !heading) throw new Error('The article has no time or title');
      const text = document.createRange();
      text.selectNodeContents(time);
      return heading.getBoundingClientRect().left - text.getBoundingClientRect().right;
    });
  expect(gap).toBeGreaterThan(0);
});

test('shows a whole menu entry that gets the focus on a phone', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 700 });
  await page.goto('/');
  await expect(page.getByRole('article')).toHaveCount(10);
  const links = page.getByRole('navigation').getByRole('link');
  const count = await links.count();
  await links.first().focus();
  const order = [...Array(count).keys()];
  for (const [step, index] of [...order, ...order.reverse().slice(1)].entries()) {
    if (step > 0) await page.keyboard.press(step < count ? 'Tab' : 'Shift+Tab');
    await expect(links.nth(index)).toBeFocused();
    const box = await links.nth(index).boundingBox();
    if (!box) throw new Error('The entry is not on the page');
    expect(box.x - OUTLINE).toBeGreaterThanOrEqual(0);
    expect(box.x + box.width + OUTLINE).toBeLessThanOrEqual(390);
    expect(await page.evaluate(() => window.scrollY)).toBe(0);
  }
});

test('shows the selected league on a phone without moving the page', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 700 });
  await page.goto('/?liga=liga-europa');
  const league = page.getByRole('link', { name: 'Liga Europa', exact: true });
  await expect(league).toBeInViewport({ ratio: 1 });
  expect(await page.evaluate(() => window.scrollY)).toBe(0);
});
