import type { Filter, Named } from './api/types';

/** The clubs of the menu. The leagues come from the API. */
export const CLUBS: Named[] = [
  { id: 'benfica', name: 'Benfica' },
  { id: 'porto', name: 'FC Porto' },
  { id: 'sporting', name: 'Sporting' },
];

export const ALL: Filter = { kind: 'all' };

/** Read the filter from the page address. An unknown club shows all news. */
export function filterFromSearch(search: string): Filter {
  const params = new URLSearchParams(search);
  const club = params.get('clube');
  if (CLUBS.some(({ id }) => id === club) && club) return { kind: 'club', id: club };
  const league = params.get('liga');
  // Only the API knows the leagues: see `knownFilter`.
  return league ? { kind: 'league', id: league } : ALL;
}

/**
 * The filter to show. An unknown league shows all news.
 * Null when it is too early to know: `leagues` is null while they load.
 */
export function knownFilter(filter: Filter, leagues: Named[] | null): Filter | null {
  if (filter.kind !== 'league') return filter;
  if (leagues === null) return null;
  return leagues.some(({ id }) => id === filter.id) ? filter : ALL;
}

export function filterToHref(filter: Filter): string {
  if (filter.kind === 'all') return '/';
  return `/?${filter.kind === 'club' ? 'clube' : 'liga'}=${encodeURIComponent(filter.id)}`;
}

export function filterName(filter: Filter, leagues: Named[] | null): string {
  if (filter.kind === 'all') return 'Todas as notícias';
  const entries = filter.kind === 'club' ? CLUBS : (leagues ?? []);
  return entries.find(({ id }) => id === filter.id)?.name ?? filter.id;
}
