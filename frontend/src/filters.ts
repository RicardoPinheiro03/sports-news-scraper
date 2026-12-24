import type { Filter } from './api/types';

export interface MenuEntry {
  id: string;
  name: string;
}

export const CLUBS: MenuEntry[] = [
  { id: 'benfica', name: 'Benfica' },
  { id: 'porto', name: 'FC Porto' },
  { id: 'sporting', name: 'Sporting' },
];

export const LEAGUES: MenuEntry[] = [
  { id: 'primeira-liga', name: 'Primeira Liga' },
  { id: 'segunda-liga', name: 'Segunda Liga' },
  { id: 'taca-de-portugal', name: 'Taça de Portugal' },
  { id: 'liga-dos-campeoes', name: 'Liga dos Campeões' },
  { id: 'liga-europa', name: 'Liga Europa' },
];

export const ALL: Filter = { kind: 'all' };

/** Read the filter from the page address. An unknown club or league shows all news. */
export function filterFromSearch(search: string): Filter {
  const params = new URLSearchParams(search);
  const club = params.get('clube');
  if (CLUBS.some(({ id }) => id === club) && club) return { kind: 'club', id: club };
  const league = params.get('liga');
  if (LEAGUES.some(({ id }) => id === league) && league) return { kind: 'league', id: league };
  return ALL;
}

export function filterToHref(filter: Filter): string {
  if (filter.kind === 'all') return '/';
  return `/?${filter.kind === 'club' ? 'clube' : 'liga'}=${encodeURIComponent(filter.id)}`;
}

export function filterName(filter: Filter): string {
  if (filter.kind === 'all') return 'Todas as notícias';
  const entries = filter.kind === 'club' ? CLUBS : LEAGUES;
  return entries.find(({ id }) => id === filter.id)?.name ?? filter.id;
}

export function clubName(id: string): string {
  return CLUBS.find((club) => club.id === id)?.name ?? id;
}
