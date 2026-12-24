import { describe, expect, it } from 'vitest';
import { parseArticlePage, parseFullArticle, parseNamedList } from './parse';
import { NewsApiError } from './types';

const RAW = {
  id: 7,
  newspaper: 'A Bola',
  title: 'Ação à portuguesa',
  url: 'https://www.abola.pt/x',
  isPremium: null,
  opensIn: 'newspaper',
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

  it('refuses an article without opensIn, and ignores a field that it does not know', () => {
    const read = (raw: object) => parseArticlePage({ articles: [raw], nextCursor: null });
    expect(() => read({ ...RAW, opensIn: undefined })).toThrow(NewsApiError);
    const [article] = read({ ...RAW, updatedAt: '2026-07-15T10:35:00Z', later: 1 }).articles;
    expect(article).toEqual(read(RAW).articles[0]);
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
      opensIn: 'browser',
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
    { type: 'list', ordered: true, items: ['um', 'dois'] },
    { type: 'list', ordered: false, items: ['três'] },
  ];
  const free = { ...RAW, isPremium: false, opensIn: 'app', content };

  it('reads every kind of part, and keeps HTML as plain text', () => {
    expect(parseFullArticle(free).content).toEqual(content);
  });

  it.each([true, false, null])(
    'has no text when the newspaper has it (isPremium %s)',
    (isPremium) => {
      const raw = { ...RAW, isPremium, opensIn: 'newspaper' };
      expect(parseFullArticle({ ...raw, content: null }).content).toBeNull();
      // The API must not send these, but a text must never get further than here.
      expect(parseFullArticle({ ...raw, content: [] }).content).toBeNull();
      expect(parseFullArticle({ ...raw, content }).content).toBeNull();
    },
  );

  it('reads the text of an article that opens in the app, also when it is premium', () => {
    expect(parseFullArticle({ ...free, isPremium: true }).content).toEqual(content);
  });

  it.each([true, false, null])('accepts an empty text (isPremium %s)', (isPremium) => {
    expect(parseFullArticle({ ...free, isPremium, content: [] }).content).toEqual([]);
  });

  it('leaves out an empty list', () => {
    const empty = { type: 'list', ordered: true, items: [] };
    expect(parseFullArticle({ ...free, content: [empty, ...content, empty] }).content).toEqual(
      content,
    );
    expect(parseFullArticle({ ...free, content: [empty] }).content).toEqual([]);
  });

  it.each<[string, unknown]>([
    ['null', null],
    ['a wrong article field', { ...free, title: 5 }],
    ['no content field', { ...RAW, isPremium: true }],
    [
      'no text on a premium article that opens in the app',
      { ...free, isPremium: true, content: null },
    ],
    ['a wrong text on an article for the newspaper', { ...RAW, content: '<p>x</p>' }],
    ['no text on a free article', { ...free, content: null }],
    ['text as one string', { ...free, content: '<p>x</p>' }],
    ...Object.entries({
      'a part that is not an object': 'x',
      'an unknown part': { type: 'html', text: '<p>x</p>' },
      'a paragraph without text': { type: 'paragraph' },
      'an empty quote': { type: 'quote', text: ' ' },
      'a list without items': { type: 'list', ordered: true },
      'an empty list that does not say if it has an order': { type: 'list', items: [] },
      'a list with one text as its items': { type: 'list', ordered: true, items: 'a' },
      'a list with a number': { type: 'list', ordered: true, items: ['a', 2] },
      'a list that does not say if it has an order': { type: 'list', items: ['a'] },
      'a list with a wrong order': { type: 'list', ordered: 'yes', items: ['a'] },
    }).map(([name, part]): [string, unknown] => [name, { ...free, content: [...content, part] }]),
  ])('refuses %s', (_name, value) => {
    expect(() => parseFullArticle(value)).toThrow(NewsApiError);
  });
});

describe('parseNamedList', () => {
  const primeira = { id: 'primeira-liga', name: 'Primeira Liga' };

  it('reads the names, and leaves out what the app does not use', () => {
    const raw = { leagues: [{ ...primeira, clubs: ['benfica'] }], later: 1 };
    expect(parseNamedList(raw, 'leagues')).toEqual([primeira]);
    expect(parseNamedList({ clubs: [] }, 'clubs')).toEqual([]);
  });

  it.each<[string, unknown]>([
    ['null', null],
    ['a list without an object', [primeira]],
    ['the wrong list', { clubs: [primeira] }],
    ['an entry that is not an object', { leagues: ['primeira-liga'] }],
    ['an entry without an id', { leagues: [primeira, { name: 'x' }] }],
    ['an empty name', { leagues: [{ ...primeira, name: ' ' }] }],
  ])('refuses %s', (_name, value) => {
    expect(() => parseNamedList(value, 'leagues')).toThrow(NewsApiError);
  });
});
