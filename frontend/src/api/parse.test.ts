import { describe, expect, it } from 'vitest';
import { parseArticlePage } from './parse';
import { NewsApiError } from './types';

const RAW = {
  id: 7,
  newspaper: 'A Bola',
  title: 'Ação à portuguesa',
  url: 'https://www.abola.pt/x',
  isPremium: null,
  publishedAt: null,
  firstSeenAt: '2026-07-15T10:35:00Z',
  clubs: ['benfica'],
};

describe('parseArticlePage', () => {
  it('reads a page and keeps the accents', () => {
    expect(parseArticlePage({ articles: [RAW], nextCursor: 'abc' })).toEqual({
      articles: [{ ...RAW, firstSeenAt: new Date('2026-07-15T10:35:00Z') }],
      nextCursor: 'abc',
    });
  });

  it('accepts an empty page', () => {
    expect(parseArticlePage({ articles: [], nextCursor: null })).toEqual({
      articles: [],
      nextCursor: null,
    });
  });

  it.each([
    ['no list', { nextCursor: null }],
    ['no cursor field', { articles: [] }],
    ['a list as the page', []],
    ['null', null],
    ...Object.entries({
      id: '7',
      newspaper: null,
      title: ' ',
      url: 5,
      isPremium: 'yes',
      publishedAt: 'yesterday',
      firstSeenAt: null,
      clubs: [3],
    }).map(([field, value]): [string, unknown] => [
      `a wrong ${field}`,
      { articles: [RAW, { ...RAW, [field]: value }], nextCursor: null },
    ]),
  ])('refuses %s', (_name, value) => {
    expect(() => parseArticlePage(value)).toThrow(NewsApiError);
  });
});
