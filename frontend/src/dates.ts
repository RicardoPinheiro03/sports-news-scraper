import type { Article } from './api/types';

const timeZone = 'Europe/Lisbon';
const timeFormat = new Intl.DateTimeFormat('pt-PT', {
  timeZone,
  hour: '2-digit',
  minute: '2-digit',
});
// The Swedish format is year-month-day, which is easy to compare.
const dayKeyFormat = new Intl.DateTimeFormat('sv-SE', { timeZone });
const dayFormat = new Intl.DateTimeFormat('pt-PT', {
  timeZone,
  weekday: 'long',
  day: 'numeric',
  month: 'long',
});

const dateTimeFormat = new Intl.DateTimeFormat('pt-PT', {
  timeZone,
  day: 'numeric',
  month: 'long',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
});

export interface Day {
  key: string;
  label: string;
  articles: Article[];
}

/** The time that the API sorts by: a newspaper can give a time that is still to come. */
export function articleTime({ publishedAt, firstSeenAt }: Article): Date {
  return publishedAt !== null && publishedAt < firstSeenAt ? publishedAt : firstSeenAt;
}

export function formatTime(time: Date): string {
  return timeFormat.format(time);
}

export function formatDateTime(time: Date): string {
  return dateTimeFormat.format(time);
}

function dayLabel(key: string, time: Date, now: Date): string {
  const today = dayKeyFormat.format(now);
  if (key === today) return 'Hoje';
  const yesterday = new Date(`${today}T00:00:00Z`);
  yesterday.setUTCDate(yesterday.getUTCDate() - 1);
  if (key === yesterday.toISOString().slice(0, 10)) return 'Ontem';
  const label = dayFormat.format(time);
  return label.charAt(0).toUpperCase() + label.slice(1);
}

/** Group articles by their day in Lisbon, the newest first. */
export function groupByDay(articles: Article[], now: Date): Day[] {
  const newestFirst = articles.toSorted(
    (a, b) => articleTime(b).getTime() - articleTime(a).getTime(),
  );
  const days: Day[] = [];
  for (const article of newestFirst) {
    const time = articleTime(article);
    const key = dayKeyFormat.format(time);
    const last = days.at(-1);
    if (last?.key === key) last.articles.push(article);
    else days.push({ key, label: dayLabel(key, time, now), articles: [article] });
  }
  return days;
}
