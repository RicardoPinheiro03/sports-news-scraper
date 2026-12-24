import { NewsApiError, type Article, type ArticlePage } from './types';

type Fields = Record<string, unknown>;

function fail(field: string): never {
  throw new NewsApiError(`Unexpected answer from the API: ${field}`);
}

function object(value: unknown, field: string): Fields {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
    ? (value as Fields)
    : fail(field);
}

function text(value: unknown, field: string): string {
  return typeof value === 'string' && value.trim() !== '' ? value : fail(field);
}

function date(value: unknown, field: string): Date {
  const parsed = new Date(text(value, field));
  return Number.isNaN(parsed.getTime()) ? fail(field) : parsed;
}

function list(value: unknown, field: string): unknown[] {
  return Array.isArray(value) ? value : fail(field);
}

function parseArticle(value: unknown): Article {
  const raw = object(value, 'article');
  const { id, isPremium } = raw;
  return {
    id: typeof id === 'number' ? id : fail('id'),
    newspaper: text(raw.newspaper, 'newspaper'),
    title: text(raw.title, 'title'),
    url: text(raw.url, 'url'),
    isPremium: typeof isPremium === 'boolean' || isPremium === null ? isPremium : fail('isPremium'),
    publishedAt: raw.publishedAt === null ? null : date(raw.publishedAt, 'publishedAt'),
    firstSeenAt: date(raw.firstSeenAt, 'firstSeenAt'),
    clubs: list(raw.clubs, 'clubs').map((club) => text(club, 'clubs')),
  };
}

/** Check the answer of the API. A wrong format is an error, never a shorter list. */
export function parseArticlePage(value: unknown): ArticlePage {
  const raw = object(value, 'page');
  return {
    articles: list(raw.articles, 'articles').map(parseArticle),
    nextCursor: raw.nextCursor === null ? null : text(raw.nextCursor, 'nextCursor'),
  };
}
