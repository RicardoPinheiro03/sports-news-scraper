import {
  NewsApiError,
  type Article,
  type ArticlePage,
  type ContentPart,
  type FullArticle,
} from './types';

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

// A time without `Z` or an offset would be read in the time zone of the browser.
const TIME_WITH_ZONE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:?\d{2})$/;

function date(value: unknown, field: string): Date {
  const source = text(value, field);
  if (!TIME_WITH_ZONE.test(source)) fail(field);
  const parsed = new Date(source);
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

function contentPart(value: unknown): ContentPart {
  const raw = object(value, 'content');
  const { type } = raw;
  if (type === 'paragraph' || type === 'subheading' || type === 'quote') {
    return { type, text: text(raw.text, 'content text') };
  }
  if (type === 'list') {
    const items = list(raw.items, 'content items').map((item) => text(item, 'content items'));
    return items.length > 0 ? { type, items } : fail('content items');
  }
  return fail('content type');
}

/** Check one article with its text. An unknown part is an error, never left out. */
export function parseFullArticle(value: unknown): FullArticle {
  const article = parseArticle(value);
  const raw = object(value, 'article');
  // Only an article that may be premium can come without text.
  if (raw.content === null && article.isPremium !== false) return { ...article, content: null };
  const content = list(raw.content, 'content').map(contentPart);
  if (content.length === 0 && article.isPremium !== true) fail('content');
  return { ...article, content };
}
