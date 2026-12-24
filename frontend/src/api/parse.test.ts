import { describe, expect, it } from 'vitest';
import { parseArticlePage, parseFullArticle } from './parse';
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

describe('times', () => {
  const read = (firstSeenAt: string) =>
    parseArticlePage({ articles: [{ ...RAW, firstSeenAt }], nextCursor: null }).articles[0]
      ?.firstSeenAt;

  it.each(['2026-07-15T11:35:00+01:00', '2026-07-15T11:35:00+0100', '2026-07-15T10:35:00.000000Z'])(
    'reads %s',
    (time) => {
      expect(read(time)).toEqual(new Date('2026-07-15T10:35:00Z'));
    },
  );

  it.each(['2026-07-15T10:35:00', '2026-07-15', '2026-07-15 10:35:00Z', '2026-13-15T10:35:00Z'])(
    'refuses %s',
    (time) => {
      expect(() => read(time)).toThrow(NewsApiError);
    },
  );

  it('refuses a publication time without a zone', () => {
    const raw = { ...RAW, publishedAt: '2026-07-15T10:35:00' };
    expect(() => parseArticlePage({ articles: [raw], nextCursor: null })).toThrow(NewsApiError);
  });
});

describe('parseFullArticle', () => {
  const content = [
    { type: 'paragraph', text: 'Primeiro <b>parágrafo</b>' },
    { type: 'subheading', text: 'Subtítulo' },
    { type: 'quote', text: 'Citação' },
    { type: 'list', items: ['um', 'dois'] },
  ];
  const free = { ...RAW, isPremium: false, content };

  it('reads every kind of part, and keeps HTML as plain text', () => {
    expect(parseFullArticle(free).content).toEqual(content);
  });

  it.each([true, null])('accepts no text when isPremium is %s', (isPremium) => {
    expect(parseFullArticle({ ...RAW, isPremium, content: null }).content).toBeNull();
  });

  it('accepts an empty text for a premium article', () => {
    expect(parseFullArticle({ ...RAW, isPremium: true, content: [] }).content).toEqual([]);
  });

  it.each<[string, unknown]>([
    ['null', null],
    ['a wrong article field', { ...free, title: 5 }],
    ['no content field', { ...RAW, isPremium: true }],
    ['no text on a free article', { ...free, content: null }],
    ['an empty text on a free article', { ...free, content: [] }],
    ['an empty text when we do not know', { ...free, isPremium: null, content: [] }],
    ['text as one string', { ...free, content: '<p>x</p>' }],
    ...Object.entries({
      'a part that is not an object': 'x',
      'an unknown part': { type: 'html', text: '<p>x</p>' },
      'a paragraph without text': { type: 'paragraph' },
      'an empty quote': { type: 'quote', text: ' ' },
      'a list without items': { type: 'list' },
      'an empty list part': { type: 'list', items: [] },
      'a list with a number': { type: 'list', items: ['a', 2] },
    }).map(([name, part]): [string, unknown] => [name, { ...free, content: [...content, part] }]),
  ])('refuses %s', (_name, value) => {
    expect(() => parseFullArticle(value)).toThrow(NewsApiError);
  });
});
