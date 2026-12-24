import { expect, test } from '@playwright/test';

// The normal build calls the API. Here the browser answers in place of the backend.
const API = '**/api/v1/articles*';

test('shows the news of the API, with a hidden script as plain text', async ({ page }) => {
  const problems: string[] = [];
  page.on('console', (message) => message.type() === 'error' && problems.push(message.text()));
  page.on('pageerror', (error) => problems.push(error.message));
  const title = '<script>document.title = "hacked"</script> Golo';
  await page.route(API, (route) =>
    route.fulfill({
      json: {
        articles: [
          {
            id: 1,
            newspaper: 'Record',
            title,
            url: 'https://www.record.pt/x',
            isPremium: false,
            publishedAt: '2026-07-15T10:30:00Z',
            firstSeenAt: '2026-07-15T10:35:00Z',
            clubs: ['benfica'],
          },
        ],
        nextCursor: null,
      },
    }),
  );
  await page.goto('/');
  await expect(page.getByRole('article')).toContainText(title);
  await expect(page).toHaveTitle('Todas as notícias | Notícias da Bola');
  await expect(page.getByText('Versão de demonstração')).toBeHidden();
  expect(problems).toEqual([]);
});

test('blocks an inline script', async ({ page }) => {
  await page.route(API, (route) => route.fulfill({ json: { articles: [], nextCursor: null } }));
  await page.goto('/');
  const ran = await page.evaluate(() => {
    const script = document.createElement('script');
    script.textContent = 'document.body.dataset.ran = "yes"';
    document.body.append(script);
    return document.body.dataset.ran;
  });
  expect(ran).toBeUndefined();
});

test('sends the user to the sign-in address after a 401', async ({ page }) => {
  await page.route(API, (route) => route.fulfill({ status: 401 }));
  await page.goto('/');
  await expect(page.getByText('Para ver as notícias, carrega em Entrar')).toBeVisible();
  await expect(page.getByRole('link', { name: 'Entrar' })).toHaveAttribute(
    'href',
    '/oauth2/authorization/keycloak',
  );
});

test('shows an error when the API does not answer with news', async ({ page }) => {
  await page.route(API, (route) => route.fulfill({ status: 503 }));
  await page.goto('/');
  await expect(page.getByRole('button', { name: 'Tentar de novo' })).toBeVisible();
});

test('breaks a long newspaper or club name on a narrow screen', async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 700 });
  await page.route(API, (route) =>
    route.fulfill({
      json: {
        articles: [
          {
            id: 1,
            newspaper: 'Jornal'.repeat(20),
            title: 'Golo',
            url: 'https://www.record.pt/x',
            isPremium: false,
            publishedAt: null,
            firstSeenAt: '2026-07-15T10:35:00Z',
            clubs: ['clube'.repeat(20)],
          },
        ],
        nextCursor: null,
      },
    }),
  );
  await page.goto('/');
  await expect(page.getByRole('article')).toBeVisible();
  const overflow = await page.evaluate(
    () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
  );
  expect(overflow).toBe(0);
});
