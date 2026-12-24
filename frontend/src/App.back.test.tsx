import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { StrictMode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { SessionApi } from './api/session';
import {
  NewsApiError,
  SignInRequiredError,
  type ArticlePage,
  type FullArticle,
  type NewsApi,
} from './api/types';
import { App } from './App';
import { article, fakeApi, NOW } from './test/articles';

const clock = () => NOW;
const news = (id: number) => article({ id, title: `Notícia ${id}` });
const page = (ids: number[], nextCursor: string | null = null): ArticlePage => ({
  articles: ids.map(news),
  nextCursor,
});
const full = (id: number): FullArticle => ({ ...news(id), content: [] });

const link = (name: string) => screen.findByRole('link', { name });
const press = async (name: string) => userEvent.click(await link(name));
const more = async () =>
  userEvent.click(await screen.findByRole('button', { name: 'Mostrar mais' }));
const rows = () => screen.queryAllByRole('article').length;

/** Two pages: `Notícia 1` and `Notícia 2`, then `Notícia 3`. */
const twoPages = () =>
  vi.fn<NewsApi['listArticles']>(async (_filter, cursor) =>
    cursor === null ? page([1, 2], 'next') : page([3]),
  );

function show(listArticles: NewsApi['listArticles'], session: SessionApi | null = null) {
  const getArticle = async (id: number) => full(id);
  render(
    <StrictMode>
      <App
        api={fakeApi({ listArticles, getArticle })}
        clock={clock}
        signInUrl="/sign-in"
        session={session}
        openPage={() => undefined}
        demo={false}
      />
    </StrictMode>,
  );
}

async function openArticle(id: number) {
  await press(`Notícia ${id}`);
  await waitFor(() => expect(screen.getByRole('heading', { level: 1 })).toHaveFocus());
}

const goBack = {
  'the back button of the browser': async () => {
    act(() => window.history.back());
    await waitFor(() => expect(window.location.pathname).toBe('/'));
  },
  'the link of the page': () => press('Voltar às notícias'),
};

beforeEach(() => {
  vi.stubGlobal('scrollY', 640);
  vi.mocked(window.scrollTo).mockClear();
});
afterEach(() => vi.unstubAllGlobals());

describe.each(Object.entries(goBack))('back from an article with %s', (_name, back) => {
  it('finds the pages, the position and the focus again', async () => {
    const list = twoPages();
    show(list);
    await more();
    await waitFor(() => expect(rows()).toBe(3));
    await openArticle(3);
    expect(window.scrollTo).toHaveBeenLastCalledWith(0, 0);
    list.mockClear();

    await back();
    await waitFor(() => expect(rows()).toBe(3));
    expect(await link('Notícia 3')).toHaveFocus();
    expect(window.scrollTo).toHaveBeenLastCalledWith(0, 640);
    expect(list).not.toHaveBeenCalled();
    expect(screen.queryByRole('button', { name: 'Mostrar mais' })).toBeNull();
  });

  it('can continue when the article opened while more news loaded', async () => {
    let answer: (value: ArticlePage) => void = () => undefined;
    const list = twoPages();
    show(list);
    await link('Notícia 1');
    list.mockImplementation(() => new Promise((resolve) => (answer = resolve)));
    await more();
    await openArticle(1);
    await act(async () => answer(page([8, 9])));

    await back();
    await waitFor(() => expect(rows()).toBe(2));
    list.mockClear().mockResolvedValue(page([3]));
    await more();
    await waitFor(() => expect(rows()).toBe(3));
    expect(list.mock.calls.map(([, cursor]) => cursor)).toEqual(['next']);
  });

  it('shows the good news, not the error of the next page', async () => {
    const list = twoPages();
    show(list);
    await link('Notícia 1');
    list.mockRejectedValue(new NewsApiError('broken'));
    await more();
    await screen.findByRole('button', { name: 'Tentar de novo' });
    await openArticle(1);
    await back();
    expect(await screen.findByRole('button', { name: 'Mostrar mais' })).toBeVisible();
    expect(rows()).toBe(2);
    expect(screen.queryByText(/Não foi possível/)).toBeNull();
  });

  it('keeps no news after a 401', async () => {
    const list = twoPages();
    show(list);
    await link('Notícia 1');
    list.mockRejectedValue(new SignInRequiredError());
    await more();
    await screen.findByText(/carrega em Entrar/);
    await openArticle(1);
    await back();
    expect(await screen.findByText(/carrega em Entrar/)).toBeVisible();
    expect(rows()).toBe(0);
  });
});

describe('fresh news', () => {
  it.each(['Todas', 'Benfica'])('load when "%s" is chosen on an article', async (name) => {
    const list = twoPages();
    show(list);
    await more();
    await waitFor(() => expect(rows()).toBe(3));
    await openArticle(3);
    list.mockClear();
    await press(name);
    await waitFor(() => expect(rows()).toBe(2));
    expect(list).toHaveBeenCalled();
    expect(list.mock.calls.every(([, cursor]) => cursor === null)).toBe(true);
    expect(window.scrollTo).toHaveBeenLastCalledWith(0, 0);
  });

  it('load for a feed that is not the last one', async () => {
    const list = twoPages();
    show(list);
    await more();
    await waitFor(() => expect(rows()).toBe(3));
    await press('Benfica');
    await waitFor(() => expect(rows()).toBe(2));
    list.mockClear();
    act(() => window.history.back());
    await waitFor(() => expect(list).toHaveBeenCalled());
    expect(list.mock.calls[0]?.[0]).toEqual({ kind: 'all' });
    await waitFor(() => expect(rows()).toBe(2));
  });
});

it('leaves the focus in the menu on the way back', async () => {
  show(twoPages());
  await openArticle(2);
  const menuLink = await link('Benfica');
  menuLink.focus();
  await goBack['the back button of the browser']();
  await link('Notícia 2');
  expect(menuLink).toHaveFocus();
});

it('does not find the kept news after a sign-out', async () => {
  const list = twoPages();
  show(list, { getMe: async () => ({ name: 'Ana' }), signOut: async () => null });
  await openArticle(1);
  await userEvent.click(await screen.findByRole('button', { name: 'Sair' }));
  await screen.findByRole('link', { name: 'Entrar' });
  await goBack['the back button of the browser']();
  expect(await screen.findByText(/Para ver as notícias/)).toBeVisible();
  expect(rows()).toBe(0);
});
