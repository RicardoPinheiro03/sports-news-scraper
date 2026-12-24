import { describe, expect, it } from 'vitest';
import { CLUBS } from '../filters';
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

  it('has some news, but not all, for each of the five leagues', async () => {
    const leagues = await api.listLeagues(new AbortController().signal);
    expect(leagues.map(({ name }) => name)).toEqual([
      'Primeira Liga',
      'Segunda Liga',
      'Taça de Portugal',
      'Liga dos Campeões',
      'Liga Europa',
    ]);
    const all = await readAll({ kind: 'all' });
    for (const { id } of leagues) {
      const articles = await readAll({ kind: 'league', id });
      expect(articles.length, id).toBeGreaterThan(0);
      expect(articles.length, id).toBeLessThan(all.length);
    }
  });

  it('has a name for 18 clubs, also for each club of the news and the menu', async () => {
    const clubs = await api.listClubs(new AbortController().signal);
    expect(new Set(clubs.map(({ id }) => id)).size).toBe(18);
    expect(clubs).toEqual(expect.arrayContaining(CLUBS));
    const used = (await readAll({ kind: 'all' })).flatMap((article) => article.clubs);
    expect(used).toContain('braga');
    expect(clubs.map(({ id }) => id)).toEqual(expect.arrayContaining(used));
  });

  it('gives text for every free article and none for a premium one', async () => {
    const { signal } = new AbortController();
    const articles = await readAll({ kind: 'all' });
    expect(articles.some(({ isPremium }) => isPremium)).toBe(true);
    for (const listed of articles) {
      const { content, ...rest } = await api.getArticle(listed.id, signal);
      expect(rest).toEqual(listed);
      expect(listed.opensIn).toBe(listed.isPremium ? 'newspaper' : 'app');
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
