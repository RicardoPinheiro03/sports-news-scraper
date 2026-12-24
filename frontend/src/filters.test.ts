import { describe, expect, it } from 'vitest';
import type { Filter } from './api/types';
import { ALL, CLUBS, filterFromSearch, filterName, filterToHref, knownFilter } from './filters';
import { LEAGUES } from './test/articles';

describe('filters', () => {
  it.each<Filter>([
    ALL,
    ...CLUBS.map(({ id }): Filter => ({ kind: 'club', id })),
    ...LEAGUES.map(({ id }): Filter => ({ kind: 'league', id })),
  ])('keeps %o in the page address', (filter) => {
    const { search } = new URL(filterToHref(filter), 'https://x.test');
    expect(knownFilter(filterFromSearch(search), LEAGUES)).toEqual(filter);
  });

  it.each(['', '?clube=', '?clube=desconhecido', '?liga=benfica', '?clube=liga-europa'])(
    'shows all news for the address "%s"',
    (search) => {
      expect(knownFilter(filterFromSearch(search), LEAGUES)).toEqual(ALL);
    },
  );

  it('waits for the leagues only when the address has a league', () => {
    expect(knownFilter(filterFromSearch('?liga=liga-europa'), null)).toBeNull();
    for (const search of ['', '?liga=', '?clube=desconhecido'])
      expect(knownFilter(filterFromSearch(search), null)).toEqual(ALL);
    const club = filterFromSearch('?clube=porto');
    expect(knownFilter(club, null)).toBe(club);
  });

  it('names a league as the API does', () => {
    expect(filterName({ kind: 'league', id: 'liga-europa' }, LEAGUES)).toBe('Liga Europa');
  });
});
