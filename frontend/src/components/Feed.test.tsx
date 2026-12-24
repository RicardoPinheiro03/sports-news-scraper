import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { act } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { NewsApiError, type ArticlePage, type NewsApi } from '../api/types';
import { createFeedMemory } from '../feedMemory';
import { ALL } from '../filters';
import { article, NOW } from '../test/articles';
import { Feed } from './Feed';

const clock = () => NOW;
const fakeList = () => vi.fn<NewsApi['listArticles']>();

function show(listArticles: NewsApi['listArticles']) {
  const api = { listArticles } as NewsApi;
  render(<Feed api={api} clock={clock} filter={ALL} memory={createFeedMemory()} />);
}

const page = (ids: number[], nextCursor: string | null = null): ArticlePage => ({
  articles: ids.map((id) => article({ id, title: `Notícia ${id}` })),
  nextCursor,
});

const link = (id: number) => screen.getByRole('link', { name: new RegExp(`Notícia ${id}`) });
const press = async (name: string) => userEvent.click(await screen.findByRole('button', { name }));

describe('focus', () => {
  it('stays where it is on the first load', async () => {
    show(fakeList().mockResolvedValue(page([1], 'next')));
    await screen.findByRole('article');
    expect(document.body).toHaveFocus();
  });

  it('stays where it is when the first load fails', async () => {
    show(fakeList().mockRejectedValue(new NewsApiError('broken')));
    await screen.findByRole('button', { name: 'Tentar de novo' });
    expect(document.body).toHaveFocus();
  });

  it('goes to the first new article after "Mostrar mais"', async () => {
    show(
      fakeList()
        .mockResolvedValueOnce(page([1, 2], 'next'))
        .mockResolvedValueOnce(page([2, 3, 4])),
    );
    await press('Mostrar mais');
    await waitFor(() => expect(link(3)).toHaveFocus());
  });

  it('goes to the retry button after an error, then to the news', async () => {
    show(
      fakeList()
        .mockResolvedValueOnce(page([1], 'next'))
        .mockRejectedValueOnce(new NewsApiError('broken'))
        .mockRejectedValueOnce(new NewsApiError('broken'))
        .mockResolvedValueOnce(page([2])),
    );
    await press('Mostrar mais');
    const retry = () => screen.getByRole('button', { name: 'Tentar de novo' });
    await waitFor(() => expect(retry()).toHaveFocus());
    await userEvent.click(retry());
    await waitFor(() => expect(retry()).toHaveFocus());
    await userEvent.click(retry());
    await waitFor(() => expect(link(2)).toHaveFocus());
  });

  it('is not taken back when the user moved it while the news loaded', async () => {
    let answer: (value: ArticlePage) => void = () => undefined;
    show(
      fakeList()
        .mockResolvedValueOnce(page([1], 'next'))
        .mockReturnValueOnce(new Promise((resolve) => (answer = resolve))),
    );
    const outside = document.body.appendChild(document.createElement('button'));
    await press('Mostrar mais');
    outside.focus();
    await act(async () => answer(page([2])));
    expect(outside).toHaveFocus();
    outside.remove();
  });
});

describe('a page with few or no articles', () => {
  const more = () => screen.getByRole('button', { name: 'Mostrar mais' });

  it('does not say that there is no news while there is more', async () => {
    show(
      fakeList()
        .mockResolvedValueOnce(page([], 'a'))
        .mockResolvedValueOnce(page([], 'b'))
        .mockResolvedValueOnce(page([1])),
    );
    await press('Mostrar mais');
    await waitFor(() => expect(more()).toHaveFocus());
    expect(screen.getByText(/Ainda não encontrámos notícias/)).toBeVisible();
    expect(screen.queryByText(/Ainda não há notícias aqui/)).toBeNull();
    await userEvent.click(more());
    await waitFor(() => expect(link(1)).toHaveFocus());
    expect(screen.queryByText(/Ainda não/)).toBeNull();
  });

  it('says that there is no news when the last page is empty too', async () => {
    show(fakeList().mockResolvedValueOnce(page([], 'a')).mockResolvedValueOnce(page([])));
    await press('Mostrar mais');
    expect(await screen.findByText(/Ainda não há notícias aqui/)).toBeVisible();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('keeps the focus at the end of the list when the last page is empty', async () => {
    show(
      fakeList()
        .mockResolvedValueOnce(page([1, 2], 'a'))
        .mockResolvedValueOnce(page([])),
    );
    await press('Mostrar mais');
    await waitFor(() => expect(link(2)).toHaveFocus());
  });
});

describe('load time', () => {
  it('is not shown as the time of an update', async () => {
    show(fakeList().mockResolvedValue(page([1])));
    await screen.findByRole('article');
    expect(screen.queryByText(/Atualizado/)).toBeNull();
  });
});
