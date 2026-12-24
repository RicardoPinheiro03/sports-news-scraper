import AxeBuilder from '@axe-core/playwright';
import { expect, test, type Page } from '@playwright/test';

// In the demo news, article 1 is free and article 2 is premium.
const FREE = 'Benfica prepara a próxima jornada com treino à porta fechada';
const PREMIUM = 'Como o Sporting mudou a saída de bola';

const overflow = (page: Page) =>
  page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);

test('opens a free article, and both ways back keep the filter', async ({ page }) => {
  await page.goto('/?clube=benfica');
  await page.getByRole('link', { name: FREE }).click();
  await expect(page).toHaveURL('/artigo/1');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(FREE);
  await expect(page.getByRole('heading', { level: 1 })).toBeFocused();
  await expect(page).toHaveTitle(`${FREE} | Notícias da Bola`);

  await page.getByRole('link', { name: 'Voltar às notícias' }).click();
  await expect(page).toHaveURL('/?clube=benfica');
  await page.getByRole('link', { name: FREE }).click();
  await page.goBack();
  await expect(page).toHaveURL('/?clube=benfica');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Benfica');
});

test('loads an article again from its address', async ({ page }) => {
  await page.goto('/artigo/1');
  await page.reload();
  await expect(page.getByRole('heading', { level: 1 })).toHaveText(FREE);
  await expect(page.getByText('Este é um texto de demonstração.')).toBeVisible();
});

test('shows numbers only on a list with an order', async ({ page }) => {
  await page.goto('/artigo/1');
  const style = (name: string) =>
    page.getByText(name).evaluate((item) => getComputedStyle(item).listStyleType);
  expect(await style('Primeiro passo de exemplo')).toBe('decimal');
  expect(await style('Primeiro ponto de exemplo')).toBe('disc');
});

test('sends a premium article to the newspaper', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByRole('link', { name: PREMIUM })).toHaveAttribute(
    'href',
    'https://www.record.pt/',
  );
  await page.goto('/artigo/2');
  await expect(page.getByText('só para assinantes do jornal')).toBeVisible();
  await expect(page.getByRole('link', { name: 'Ler no site do jornal' })).toHaveAttribute(
    'href',
    'https://www.record.pt/',
  );
  await expect(page.getByText('Este é um texto de demonstração.')).toBeHidden();
});

test('fits a screen that is 320px wide', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 700 });
  await page.goto('/artigo/1');
  await expect(page.getByText('Fim do texto de demonstração.')).toBeVisible();
  expect(await overflow(page)).toBe(0);
});

for (const colorScheme of ['light', 'dark'] as const) {
  test(`has no accessibility problems in ${colorScheme} mode`, async ({ page }) => {
    await page.emulateMedia({ colorScheme });
    for (const address of ['/artigo/1', '/artigo/2', '/artigo/999']) {
      await page.goto(address);
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
      expect((await new AxeBuilder({ page }).analyze()).violations).toEqual([]);
    }
  });
}
