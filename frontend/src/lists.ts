import { createContext, useContext, useEffect, useState } from 'react';
import type { Named, NewsApi } from './api/types';
import { CLUBS } from './filters';

/** The clubs of the API. Empty while they load, or when that fails. */
export const ClubsContext = createContext<Named[]>([]);

/** Gives the name of a club, or its id when nobody knows the name. */
export function useClubName(): (id: string) => string {
  const clubs = useContext(ClubsContext);
  return (id) => [...clubs, ...CLUBS].find((club) => club.id === id)?.name ?? id;
}

/**
 * Loads the leagues and the clubs once. `leagues` is null while they load.
 * The feed works without these lists, so a failure only gives an empty list.
 */
export function useLists(api: NewsApi): { leagues: Named[] | null; clubs: Named[] } {
  const [leagues, setLeagues] = useState<Named[] | null>(null);
  const [clubs, setClubs] = useState<Named[]>([]);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const load = (request: Promise<Named[]>, set: (list: Named[]) => void) =>
      request
        .catch((): Named[] => [])
        .then((list) => {
          if (!signal.aborted) set(list);
        });
    void load(api.listLeagues(signal), setLeagues);
    void load(api.listClubs(signal), setClubs);
    return () => controller.abort();
  }, [api]);

  return { leagues, clubs };
}
