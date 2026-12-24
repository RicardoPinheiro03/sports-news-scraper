import type { Article } from '../api/types';

export const NOW = new Date('2026-07-15T12:00:00Z');

export function article(changes: Partial<Article> = {}): Article {
  return {
    id: 1,
    newspaper: 'Record',
    title: 'Título de teste',
    url: 'https://www.record.pt/teste',
    isPremium: false,
    publishedAt: new Date('2026-07-15T10:30:00Z'),
    firstSeenAt: new Date('2026-07-15T10:35:00Z'),
    clubs: [],
    ...changes,
  };
}
