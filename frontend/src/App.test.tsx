import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { act } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { createDemoNewsApi } from './api/demo';
import {
  NewsApiError,
  SignInRequiredError,
  type Article,
  type ArticlePage,
  type NewsApi,
} from './api/types';
import { App } from './App';
import { article, NOW } from './test/articles';

const clock = () => NOW;

function page(articles: Article[], nextCursor: string | null = null): ArticlePage {
  return { articles, nextCursor };
}

function show(listArticles: NewsApi['listArticles'], signInUrl: string | null = '/sign-in') {
  render(<App api={{ listArticles }} clock={clock} signInUrl={signInUrl} demo={false} />);
}

const fakeList = () => vi.fn<NewsApi['listArticles']>();

describe('feed', () => {
  it('shows a loading message and then the news', async () => {
    show(fakeList().mockResolvedValue(page([article({ clubs: ['porto'] })])));
    expect(screen.getByText('A carregar notícias…')).toBeVisible();

    const row = await screen.findByRole('article');
    expect(within(row).getByText('11:30')).toBeVisible();
    expect(within(row).getByText('Record')).toBeVisible();
    expect(within(row).getByText('FC Porto')).toBeVisible();
    expect(within(row).queryByText('Só para assinantes')).toBeNull();
    const link = within(row).getByRole('link', { name: /Título de teste/ });
    expect(link).toHaveAttribute('href', 'https://www.record.pt/teste');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    expect(screen.queryByText('A carregar notícias…')).toBeNull();
  });

  it('marks a premium article', async () => {
    show(fakeList().mockResolvedValue(page([article({ isPremium: true })])));
    expect(await screen.findByText('Só para assinantes')).toBeVisible();
  });

  it('shows a title with HTML as text', async () => {
    const title = '<img src=x onerror="alert(1)"> Golo';
    show(fakeList().mockResolvedValue(page([article({ title })])));
    expect(await screen.findByText(title)).toBeVisible();
    expect(document.querySelector('img')).toBeNull();
  });

  it('does not open an unsafe link', async () => {
    show(fakeList().mockResolvedValue(page([article({ url: 'javascript:alert(1)' })])));
    const row = await screen.findByRole('article');
    expect(within(row).queryByRole('link')).toBeNull();
    expect(within(row).getByText('Ligação indisponível')).toBeVisible();
  });

  it('says when there is no news', async () => {
    show(fakeList().mockResolvedValue(page([])));
    expect(await screen.findByText(/Ainda não há notícias aqui/)).toBeVisible();
  });

  it('loads the next page and shows a repeated article once', async () => {
    const list = fakeList()
      .mockResolvedValueOnce(page([article({ id: 1 }), article({ id: 2 })], 'next'))
      .mockResolvedValueOnce(page([article({ id: 2 }), article({ id: 3 })]));
    show(list);
    await userEvent.click(await screen.findByRole('button', { name: 'Mostrar mais' }));
    await waitFor(() => expect(screen.getAllByRole('article')).toHaveLength(3));
    expect(list.mock.calls[1]?.[1]).toBe('next');
    expect(screen.queryByRole('button', { name: 'Mostrar mais' })).toBeNull();
  });

  it('shows an error and can try again', async () => {
    show(
      fakeList()
        .mockRejectedValueOnce(new NewsApiError('broken'))
        .mockResolvedValueOnce(page([article()])),
    );
    await userEvent.click(await screen.findByRole('button', { name: 'Tentar de novo' }));
    expect(await screen.findByRole('article')).toBeVisible();
    expect(screen.queryByText(/Não foi possível/)).toBeNull();
  });

  it('keeps the news when the next page fails, and tries the same page again', async () => {
    const list = fakeList()
      .mockResolvedValueOnce(page([article({ id: 1 })], 'next'))
      .mockRejectedValueOnce(new NewsApiError('broken'))
      .mockResolvedValueOnce(page([article({ id: 2 })]));
    show(list);
    await userEvent.click(await screen.findByRole('button', { name: 'Mostrar mais' }));
    const retry = await screen.findByRole('button', { name: 'Tentar de novo' });
    expect(screen.getAllByRole('article')).toHaveLength(1);
    await userEvent.click(retry);
    await waitFor(() => expect(screen.getAllByRole('article')).toHaveLength(2));
    expect(list.mock.calls[2]?.[1]).toBe('next');
  });

  it('asks for a sign-in when the backend wants one', async () => {
    show(fakeList().mockRejectedValue(new SignInRequiredError()));
    expect(await screen.findByText(/carrega em Entrar/)).toBeVisible();
    expect(screen.queryByRole('button', { name: 'Tentar de novo' })).toBeNull();
  });
});

describe('menu', () => {
  const showDemo = () => show(createDemoNewsApi(clock).listArticles);

  it('has the three big clubs and the leagues', () => {
    showDemo();
    const names = (title: string) =>
      within(screen.getByRole('region', { name: title }))
        .getAllByRole('link')
        .map((link) => link.textContent);
    expect(names('Clubes')).toEqual(['Todas', 'Benfica', 'FC Porto', 'Sporting']);
    expect(names('Competições')).toEqual([
      'Primeira Liga',
      'Segunda Liga',
      'Taça de Portugal',
      'Liga dos Campeões',
      'Liga Europa',
    ]);
  });

  it('shows only the news of the selected club', async () => {
    showDemo();
    await userEvent.click(screen.getByRole('link', { name: 'Benfica' }));
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Benfica');
    expect(screen.getByRole('link', { name: 'Benfica' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('link', { name: 'Todas' })).not.toHaveAttribute('aria-current');
    expect(window.location.search).toBe('?clube=benfica');
    expect(document.title).toBe('Benfica | Notícias da Bola');
    for (const row of await screen.findAllByRole('article')) {
      expect(within(row).getByText('Benfica')).toBeVisible();
    }
  });

  it('starts with the league in the address', async () => {
    window.history.replaceState(null, '', '/?liga=segunda-liga');
    showDemo();
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Segunda Liga');
    expect(await screen.findAllByRole('article')).toHaveLength(2);
  });

  it('follows the back button', () => {
    window.history.replaceState(null, '', '/?clube=porto');
    showDemo();
    act(() => {
      window.history.replaceState(null, '', '/');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Todas as notícias');
  });

  it('ignores a slow answer for the previous club', async () => {
    let answerBenfica: (value: ArticlePage) => void = () => undefined;
    window.history.replaceState(null, '', '/?clube=benfica');
    show(async (filter) =>
      filter.kind === 'club' && filter.id === 'benfica'
        ? new Promise<ArticlePage>((resolve) => (answerBenfica = resolve))
        : page([article({ title: 'Notícia do Porto' })]),
    );
    await userEvent.click(screen.getByRole('link', { name: 'FC Porto' }));
    await screen.findByText('Notícia do Porto');
    await act(async () => answerBenfica(page([article({ title: 'Notícia do Benfica' })])));
    expect(screen.queryByText('Notícia do Benfica')).toBeNull();
    expect(screen.getByText('Notícia do Porto')).toBeVisible();
  });
});

describe('login button', () => {
  it('goes to the sign-in page', async () => {
    show(fakeList().mockResolvedValue(page([])), '/sign-in');
    expect(screen.getByRole('link', { name: 'Entrar' })).toHaveAttribute('href', '/sign-in');
    await screen.findByText(/Ainda não há notícias/);
  });

  it('says that sign-in is not ready when there is no backend', async () => {
    show(fakeList().mockResolvedValue(page([])), null);
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(screen.getByText(/Ainda não é possível entrar/)).toBeVisible();
  });
});
