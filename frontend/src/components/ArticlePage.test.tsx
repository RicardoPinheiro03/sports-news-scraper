import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import {
  ArticleNotFoundError,
  NewsApiError,
  SignInRequiredError,
  type FullArticle,
  type NewsApi,
} from '../api/types';
import { article } from '../test/articles';
import { ArticlePage } from './ArticlePage';

const SCRIPT = '<img src=x onerror="alert(1)">';

function full(changes: Partial<FullArticle> = {}): FullArticle {
  return {
    ...article({ clubs: ['porto'] }),
    content: [
      { type: 'paragraph', text: `Um parágrafo ${SCRIPT}` },
      { type: 'subheading', text: 'Um subtítulo' },
      { type: 'quote', text: 'Uma citação' },
      { type: 'list', items: ['um', 'um'] },
    ],
    ...changes,
  };
}

function show(getArticle: NewsApi['getArticle'], id: number | null = 1) {
  const onBack = vi.fn();
  const api: NewsApi = { getArticle, listArticles: vi.fn() };
  const view = render(<ArticlePage api={api} id={id} backHref="/?clube=porto" onBack={onBack} />);
  return { onBack, ...view };
}

const fakeGet = () => vi.fn<NewsApi['getArticle']>();
const original = () => screen.getByRole('link', { name: /Ler no site do jornal/ });

describe('ArticlePage', () => {
  it('shows a loading message and then the article, as text only', async () => {
    show(fakeGet().mockResolvedValue(full()));
    expect(screen.getByText('A carregar a notícia…')).toBeVisible();

    const h1 = await screen.findByRole('heading', { level: 1 });
    expect(h1).toHaveTextContent('Título de teste');
    expect(h1).toHaveFocus();
    expect(screen.getByRole('heading', { level: 2 })).toHaveTextContent('Um subtítulo');
    expect(screen.getByText(`Um parágrafo ${SCRIPT}`)).toBeVisible();
    expect(document.querySelector('img')).toBeNull();
    expect(screen.getByText('Uma citação').tagName).toBe('BLOCKQUOTE');
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(screen.getByText('Record')).toBeVisible();
    expect(screen.getByText('FC Porto')).toBeVisible();
    // Summer time in Lisbon.
    expect(screen.getByText(/15 de julho de 2026.*11:30/)).toBeVisible();
    expect(original()).toHaveAttribute('href', 'https://www.record.pt/teste');
    expect(original()).toHaveAttribute('target', '_blank');
    expect(original()).toHaveAttribute('rel', 'noopener noreferrer');
    expect(document.title).toBe('Título de teste | Notícias da Bola');
  });

  it('has a link back, which a plain click handles in the app', async () => {
    const { onBack } = show(fakeGet().mockResolvedValue(full()));
    const back = screen.getByRole('link', { name: 'Voltar às notícias' });
    expect(back).toHaveAttribute('href', '/?clube=porto');
    await userEvent.click(back);
    expect(onBack).toHaveBeenCalledOnce();
    await screen.findByRole('heading', { level: 1 });
  });

  it('never shows the text of a premium article', async () => {
    show(fakeGet().mockResolvedValue(full({ isPremium: true })));
    expect(await screen.findByText(/só para assinantes do jornal/)).toBeVisible();
    expect(screen.queryByText('Uma citação')).toBeNull();
    expect(original()).toHaveAttribute('href', 'https://www.record.pt/teste');
  });

  it('says when there is no text and we do not know why', async () => {
    show(fakeGet().mockResolvedValue(full({ isPremium: null, content: null })));
    expect(await screen.findByText(/Não temos o texto desta notícia/)).toBeVisible();
    expect(original()).toBeVisible();
  });

  it('does not open an unsafe link', async () => {
    show(fakeGet().mockResolvedValue(full({ url: 'javascript:alert(1)' })));
    expect(await screen.findByText('Ligação indisponível')).toBeVisible();
    expect(screen.getAllByRole('link')).toHaveLength(1);
  });

  it('asks for a sign-in when the backend wants one', async () => {
    show(fakeGet().mockRejectedValue(new SignInRequiredError()));
    expect(await screen.findByText(/carrega em Entrar/)).toBeVisible();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('says when the article does not exist', async () => {
    show(fakeGet().mockRejectedValue(new ArticleNotFoundError()));
    expect(await screen.findByText(/não existe ou já não está disponível/)).toBeVisible();
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Notícia não encontrada');
    expect(document.title).toBe('Notícia não encontrada | Notícias da Bola');
  });

  it('does not ask the API without an id', () => {
    const get = fakeGet();
    show(get, null);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Notícia não encontrada');
    expect(get).not.toHaveBeenCalled();
  });

  it('shows an error and can try again', async () => {
    show(fakeGet().mockRejectedValueOnce(new NewsApiError('broken')).mockResolvedValueOnce(full()));
    await userEvent.click(await screen.findByRole('button', { name: 'Tentar de novo' }));
    expect(await screen.findByText('Uma citação')).toBeVisible();
    expect(screen.queryByText(/Não foi possível/)).toBeNull();
  });

  it('stops the request when the reader leaves', () => {
    const get = fakeGet().mockReturnValue(new Promise(() => undefined));
    const { unmount } = show(get);
    const signal = get.mock.calls[0]?.[1];
    expect(signal?.aborted).toBe(false);
    unmount();
    expect(signal?.aborted).toBe(true);
  });
});
