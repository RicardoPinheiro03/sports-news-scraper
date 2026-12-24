import { describe, expect, it } from 'vitest';
import { CLUBS, LEAGUES } from '../filters';
import { safeArticleUrl } from '../links';
import { NOW } from '../test/articles';
import { createDemoNewsApi } from './demo';
import { ArticleNotFoundError, type Article, type Filter } from './types';

const api = createDemoNewsApi(() => NOW);

async function readAll(filter: Filter): Promise<Article[]> {
  const { signal } = new AbortController();
  const articles: Article[] = [];
  let cursor: string | null = null;
  do {
    const page = await api.listArticles(filter, cursor, signal);
    articles.push(...page.articles);
    cursor = page.nextCursor;
  } while (cursor !== null);
  return articles;
}

describe('createDemoNewsApi', () => {
  it('gives every article once, over more than one page', async () => {
    const ids = (await readAll({ kind: 'all' })).map(({ id }) => id);
    expect(ids.length).toBeGreaterThan(10);
    expect(new Set(ids).size).toBe(ids.length);
  });

  it.each(CLUBS)('has only news about $name', async ({ id }) => {
    const articles = await readAll({ kind: 'club', id });
    expect(articles.length).toBeGreaterThan(0);
    expect(articles.every(({ clubs }) => clubs.includes(id))).toBe(true);
  });

  it.each(LEAGUES)('has some news, but not all, for $name', async ({ id }) => {
    const articles = await readAll({ kind: 'league', id });
    expect(articles.length).toBeGreaterThan(0);
    expect(articles.length).toBeLessThan((await readAll({ kind: 'all' })).length);
  });

  it('gives text for every free article and none for a premium one', async () => {
    const { signal } = new AbortController();
    const articles = await readAll({ kind: 'all' });
    expect(articles.some(({ isPremium }) => isPremium)).toBe(true);
    for (const listed of articles) {
      const { content, ...rest } = await api.getArticle(listed.id, signal);
      expect(rest).toEqual(listed);
      if (listed.isPremium) expect(content).toBeNull();
      else expect(new Set(content?.map(({ type }) => type)).size).toBe(4);
    }
  });

  it.each([0, 999])('does not have the article %i', async (id) => {
    const { signal } = new AbortController();
    await expect(api.getArticle(id, signal)).rejects.toThrow(ArticleNotFoundError);
  });

  it('has only links that the app can open', async () => {
    for (const { url } of await readAll({ kind: 'all' })) expect(safeArticleUrl(url)).toBe(url);
  });
});
