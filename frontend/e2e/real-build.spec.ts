import { expect, test, type Page } from '@playwright/test';

// The normal build calls the API. Here the browser answers in place of the backend.
const API = '**/api/v1/articles*';
const LEAGUES = '**/api/v1/leagues';
const CLUBS = '**/api/v1/clubs';

const ARTICLE = {
  id: 1,
  newspaper: 'Record',
  title: 'Golo',
  url: 'https://www.record.pt/x',
  isPremium: false,
  opensIn: 'app',
  publishedAt: '2026-07-15T10:30:00Z',
  firstSeenAt: '2026-07-15T10:35:00Z',
  updatedAt: '2026-07-15T10:35:00Z',
  clubs: ['braga'],
};

/** Answers with this one article, and keeps the addresses that the app asked for. */
async function fakeNews(page: Page) {
  const asked: string[] = [];
  await page.route(API, (route) => {
    const { pathname, search } = new URL(route.request().url());
    asked.push(pathname + search);
    return route.fulfill({ json: { articles: [ARTICLE], nextCursor: null } });
  });
  return asked;
}

test.beforeEach(async ({ page }) => {
  await page.route('**/api/v1/me', (route) => route.fulfill({ json: { name: 'Ana' } }));
  await page.route(LEAGUES, (route) =>
    route.fulfill({
      json: { leagues: [{ id: 'primeira-liga', name: 'Primeira Liga', clubs: ['braga'] }] },
    }),
  );
  await page.route(CLUBS, (route) =>
    route.fulfill({ json: { clubs: [{ id: 'braga', name: 'Braga' }] } }),
  );
});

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
            opensIn: 'app',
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
  for (const address of [API, LEAGUES, CLUBS])
    await page.route(address, (route) => route.fulfill({ status: 401 }));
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
            opensIn: 'app',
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

for (const width of [320, 800]) {
  test(`breaks a long league name on a screen that is ${width}px wide`, async ({ page }) => {
    await page.setViewportSize({ width, height: 700 });
    const name = 'Supercompetição'.repeat(6);
    await fakeNews(page);
    await page.route(LEAGUES, (route) =>
      route.fulfill({ json: { leagues: [{ id: 'longa', name, clubs: [] }] } }),
    );
    await page.goto('/?liga=longa');
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(name);
    await expect(page.getByRole('article')).toBeVisible();
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(overflow).toBe(0);
    const link = page.getByRole('link', { name });
    await expect(link).toBeInViewport({ ratio: 1 });
    expect(await link.evaluate((entry) => entry.scrollWidth - entry.clientWidth)).toBe(0);
  });
}

test('takes the leagues and the club names from the API', async ({ page }) => {
  const asked = await fakeNews(page);
  await page.goto('/');
  await expect(page.getByRole('article')).toContainText('Braga');
  await page.getByRole('link', { name: 'Primeira Liga', exact: true }).click();
  await expect(page).toHaveURL('/?liga=primeira-liga');
  await expect(page.getByRole('heading', { level: 1 })).toHaveText('Primeira Liga');
  await expect(page.getByRole('article')).toBeVisible();
  expect(asked).toEqual(['/api/v1/articles', '/api/v1/articles?league=primeira-liga']);
});

for (const [league, request] of [
  ['primeira-liga', '/api/v1/articles?league=primeira-liga'],
  ['desconhecida', '/api/v1/articles'],
] as const) {
  test(`sends one request for the address of the league ${league}`, async ({ page }) => {
    const asked = await fakeNews(page);
    await page.goto(`/?liga=${league}`);
    await expect(page.getByRole('article')).toBeVisible();
    expect(asked).toEqual([request]);
  });
}

test('shows the news also when the lists fail', async ({ page }) => {
  await fakeNews(page);
  for (const address of [LEAGUES, CLUBS])
    await page.route(address, (route) => route.fulfill({ status: 503 }));
  await page.goto('/');
  await expect(page.getByRole('article')).toContainText('braga');
  await expect(page.getByRole('navigation').getByRole('link')).toHaveText([
    'Todas',
    'Benfica',
    'FC Porto',
    'Sporting',
  ]);
});

test('shows a selected league on a phone also when the leagues arrive late', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 700 });
  await fakeNews(page);
  const leagues = Array.from({ length: 8 }, (_, index) => ({
    id: `liga-${index}`,
    name: `Competição ${index}`,
    clubs: [],
  }));
  await page.route(LEAGUES, async (route) => {
    await expect(page.getByRole('link', { name: 'Benfica' })).toBeVisible();
    await route.fulfill({ json: { leagues } });
  });
  await page.goto('/?liga=liga-7');
  await expect(page.getByRole('link', { name: 'Competição 7' })).toBeInViewport({ ratio: 1 });
  expect(await page.evaluate(() => window.scrollY)).toBe(0);
});

test('keeps looking when a page has no news but there is more', async ({ page }) => {
  await page.route(API, (route) =>
    route.fulfill({
      json: route.request().url().includes('cursor=next')
        ? { articles: [ARTICLE], nextCursor: null }
        : { articles: [], nextCursor: 'next' },
    }),
  );
  await page.goto('/');
  await page.getByRole('button', { name: 'Mostrar mais' }).click();
  await expect(page.getByRole('article')).toHaveCount(1);
});
