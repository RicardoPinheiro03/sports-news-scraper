import {
  NewsApiError,
  type Article,
  type ArticlePage,
  type ContentPart,
  type FullArticle,
  type Named,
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
  const { id, isPremium, opensIn } = raw;
  return {
    id: typeof id === 'number' ? id : fail('id'),
    newspaper: text(raw.newspaper, 'newspaper'),
    title: text(raw.title, 'title'),
    url: text(raw.url, 'url'),
    isPremium: typeof isPremium === 'boolean' || isPremium === null ? isPremium : fail('isPremium'),
    opensIn: opensIn === 'app' || opensIn === 'newspaper' ? opensIn : fail('opensIn'),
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

/** Null for an empty list, which has nothing to show. */
function contentPart(value: unknown): ContentPart | null {
  const raw = object(value, 'content');
  const { type } = raw;
  if (type === 'paragraph' || type === 'subheading' || type === 'quote') {
    return { type, text: text(raw.text, 'content text') };
  }
  if (type === 'list') {
    const items = list(raw.items, 'content items').map((item) => text(item, 'content items'));
    const ordered = typeof raw.ordered === 'boolean' ? raw.ordered : fail('content ordered');
    return items.length > 0 ? { type, ordered, items } : null;
  }
  return fail('content type');
}

/** Check one article with its text. An unknown part is an error, never left out. `content` can be empty. */
export function parseFullArticle(value: unknown): FullArticle {
  const article = parseArticle(value);
  const raw = object(value, 'article');
  if (article.opensIn === 'newspaper') {
    // Never keep a text that only the newspaper may show, even if it arrives.
    if (raw.content !== null) list(raw.content, 'content');
    return { ...article, content: null };
  }
  const content = list(raw.content, 'content')
    .map(contentPart)
    .filter((part) => part !== null);
  return { ...article, content };
}

/** Check the list of clubs or leagues, which is in the field with that name. */
export function parseNamedList(value: unknown, field: 'clubs' | 'leagues'): Named[] {
  return list(object(value, field)[field], field).map((entry) => {
    const raw = object(entry, field);
    return { id: text(raw.id, `${field} id`), name: text(raw.name, `${field} name`) };
  });
}
