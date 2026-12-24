import { describe, expect, it } from 'vitest';
import { articleTime, formatTime, groupByDay, formatDateTime } from './dates';
import { article, NOW } from './test/articles';

const at = (id: number, time: string) =>
  article({ id, publishedAt: new Date(time), firstSeenAt: new Date(time) });

describe('formatTime', () => {
  it('uses Lisbon time in summer and winter', () => {
    expect(formatTime(new Date('2026-07-15T10:30:00Z'))).toBe('11:30');
    expect(formatTime(new Date('2026-01-15T10:30:00Z'))).toBe('10:30');
  });
});

describe('groupByDay', () => {
  it('names the days and puts the newest first', () => {
    const days = groupByDay(
      [
        at(1, '2026-07-13T09:00:00Z'),
        at(2, '2026-07-15T08:00:00Z'),
        at(3, '2026-07-14T09:00:00Z'),
        at(4, '2026-07-15T10:00:00Z'),
      ],
      NOW,
    );
    expect(days.map(({ label, articles }) => [label, articles.map(({ id }) => id)])).toEqual([
      ['Hoje', [4, 2]],
      ['Ontem', [3]],
      ['Segunda-feira, 13 de julho', [1]],
    ]);
  });

  it('changes the day at midnight in Lisbon, not in UTC', () => {
    // 23:30 UTC is 00:30 of the next day in Lisbon in summer.
    const days = groupByDay([at(1, '2026-07-14T23:30:00Z'), at(2, '2026-07-14T22:30:00Z')], NOW);
    expect(days.map(({ label }) => label)).toEqual(['Hoje', 'Ontem']);
  });

  it('finds yesterday when the clock changed in the night', () => {
    const days = groupByDay([at(1, '2026-10-24T12:00:00Z')], new Date('2026-10-25T23:30:00Z'));
    expect(days[0]?.label).toBe('Ontem');
  });

  it('uses the time of the first check when the newspaper has no time', () => {
    const days = groupByDay(
      [article({ publishedAt: null, firstSeenAt: new Date('2026-07-14T09:00:00Z') })],
      NOW,
    );
    expect(days[0]?.label).toBe('Ontem');
  });
});

describe('articleTime', () => {
  const early = new Date('2026-07-15T09:00:00Z');
  const late = new Date('2026-07-16T09:00:00Z');

  it.each([
    ['the publication', early, late, early],
    ['the first check, when the publication is later', late, early, early],
    ['the first check, when the newspaper has no time', null, late, late],
  ])('is the time of %s', (_name, publishedAt, firstSeenAt, expected) => {
    expect(articleTime(article({ publishedAt, firstSeenAt }))).toEqual(expected);
  });

  it('does not put an article dated tomorrow first', () => {
    const days = groupByDay(
      [at(1, '2026-07-15T10:00:00Z'), article({ id: 2, publishedAt: late, firstSeenAt: early })],
      NOW,
    );
    expect(days.map(({ label, articles }) => [label, articles.map(({ id }) => id)])).toEqual([
      ['Hoje', [1, 2]],
    ]);
  });
});

describe('formatDateTime', () => {
  it('writes the day and the time in Lisbon', () => {
    // In summer Lisbon is one hour ahead of UTC, so this is already the next day.
    const written = formatDateTime(new Date('2026-07-15T23:30:00Z'));
    expect(written).toContain('16 de julho de 2026');
    expect(written).toContain('00:30');
  });
});
