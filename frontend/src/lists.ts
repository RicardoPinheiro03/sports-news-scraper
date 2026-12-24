import {
  createContext,
  useContext,
  useEffect,
  useState,
  type Dispatch,
  type SetStateAction,
} from 'react';
import type { Named, NewsApi } from './api/types';
import { CLUBS } from './filters';

const NO_CLUBS: Named[] = [];

/** The clubs of the API. Empty while they load, or when that fails. */
export const ClubsContext = createContext<Named[]>(NO_CLUBS);

/** Gives the name of a club, or its id when nobody knows the name. */
export function useClubName(): (id: string) => string {
  const clubs = useContext(ClubsContext);
  return (id) => [...clubs, ...CLUBS].find((club) => club.id === id)?.name ?? id;
}

/** `api` is the one that gave the list, or that failed to give it. */
interface Loaded {
  api: NewsApi;
  list: Named[];
}

/**
 * Loads the leagues and the clubs once for each `api`. `leagues` is null while they load.
 * The feed works without these lists, so a failure only gives an empty list.
 * A new `api`, after a sign-in or sign-out, keeps the names that are already here.
 */
export function useLists(api: NewsApi): { leagues: Named[] | null; clubs: Named[] } {
  const [leagues, setLeagues] = useState<Loaded | null>(null);
  const [clubs, setClubs] = useState<Loaded | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const load = (request: Promise<Named[]>, set: Dispatch<SetStateAction<Loaded | null>>) =>
      request
        .catch(() => null)
        .then((list) => {
          if (!signal.aborted) set((last) => ({ api, list: list ?? last?.list ?? [] }));
        });
    void load(api.listLeagues(signal), setLeagues);
    void load(api.listClubs(signal), setClubs);
    return () => controller.abort();
  }, [api]);

  // An empty list of the `api` before was a failure, so wait for the new answer.
  const known = leagues && (leagues.api === api || leagues.list.length > 0);
  return { leagues: known ? leagues.list : null, clubs: clubs?.list ?? NO_CLUBS };
}
