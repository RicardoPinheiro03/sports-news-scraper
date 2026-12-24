import { describe, expect, it } from 'vitest';
import type { Filter } from './api/types';
import { ALL, CLUBS, clubName, filterFromSearch, filterToHref, LEAGUES } from './filters';

describe('filters', () => {
  it.each<Filter>([
    ALL,
    ...CLUBS.map(({ id }): Filter => ({ kind: 'club', id })),
    ...LEAGUES.map(({ id }): Filter => ({ kind: 'league', id })),
  ])('keeps %o in the page address', (filter) => {
    expect(filterFromSearch(new URL(filterToHref(filter), 'https://x.test').search)).toEqual(
      filter,
    );
  });

  it.each(['', '?clube=', '?clube=desconhecido', '?liga=benfica', '?clube=liga-europa'])(
    'shows all news for the address "%s"',
    (search) => {
      expect(filterFromSearch(search)).toEqual(ALL);
    },
  );

  it('shows the id of a club that is not in the menu', () => {
    expect(clubName('braga')).toBe('braga');
  });
});
