import { vi } from 'vitest';
import type { Article, Named, NewsApi } from '../api/types';

export const NOW = new Date('2026-07-15T12:00:00Z');

export function article(changes: Partial<Article> = {}): Article {
  return {
    id: 1,
    newspaper: 'Record',
    title: 'Título de teste',
    url: 'https://www.record.pt/teste',
    isPremium: false,
    opensIn: 'app',
    publishedAt: new Date('2026-07-15T10:30:00Z'),
    firstSeenAt: new Date('2026-07-15T10:35:00Z'),
    clubs: [],
    ...changes,
  };
}

export const LEAGUES: Named[] = [
  { id: 'primeira-liga', name: 'Primeira Liga' },
  { id: 'liga-europa', name: 'Liga Europa' },
];

/** An API that knows the leagues and one club, and has no news. */
export function fakeApi(changes: Partial<NewsApi> = {}): NewsApi {
  return {
    listArticles: vi.fn<NewsApi['listArticles']>(async () => ({ articles: [], nextCursor: null })),
    getArticle: vi.fn<NewsApi['getArticle']>(),
    listLeagues: vi.fn<NewsApi['listLeagues']>(async () => LEAGUES),
    listClubs: vi.fn<NewsApi['listClubs']>(async () => [{ id: 'braga', name: 'Braga' }]),
    ...changes,
  };
}
