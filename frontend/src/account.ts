import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { SessionApi, User } from './api/session';
import { SIGNED_OUT_API, watchSignIn, type Access } from './api/signIn';
import type { NewsApi } from './api/types';

interface Options {
  newsApi: NewsApi;
  /** Null while there is no backend to sign in to. */
  session: SessionApi | null;
  /** Leaves the app for another address. */
  openPage: (address: string) => void;
  /** Shows a message in the header. Null removes it. */
  onNotice: (text: string | null) => void;
}

export interface AccountState {
  /** Null when nobody is signed in: only a 401 says that. */
  user: User | null | 'loading' | 'failed';
  /** False while everybody can read the news, and until the first answer of the news. */
  needsSignIn: boolean;
  /** True while a pressed button does its work. */
  busy: boolean;
  /** Asks again who is signed in. */
  retry: () => void;
  signOut: () => Promise<void>;
  /** The news for this user. It is a new object when the user changes. */
  api: NewsApi;
  /** Changes with the user. As a `key`, it removes the news of the user before. */
  visit: number;
}

/** The time that one user looks at the page. */
interface Visit {
  /** The same object as long as the same news can stay on the page. */
  page: { number: number; signedOut: boolean };
  /** The name that the news on the page belong to. Undefined until we know it. */
  owner: string | null | undefined;
  /** True from the moment that the browser shows an old copy of the page until `/me` answers. */
  oldCopy: boolean;
}

/** One 401 stays true until a reload: a late answer can be from before the session ended. */
function accessAfterAnswer(last: Access | null, next: Access): Access {
  if (last === 'sign-in' || next === 'sign-in') return 'sign-in';
  return next === 'unknown' ? (last ?? next) : next;
}

const newVisit = (last: Visit, owner: string | null): Visit => ({
  // `signedOut` stops every request for news.
  page: { number: last.page.number + 1, signedOut: owner === null },
  owner,
  oldCopy: false,
});

/** `owner` is what `/me` says. */
function visitAfterAnswer(last: Visit, owner: string | null): Visit {
  // The first answer is about the user who already gets the news.
  const first = last.owner === undefined && !last.oldCopy;
  return first || last.owner === owner ? { ...last, owner, oldCopy: false } : newVisit(last, owner);
}

/** Knows who is signed in, and follows each 401 of the news. */
export function useAccount({ newsApi, session, openPage, onNotice }: Options): AccountState {
  const [user, setUser] = useState<AccountState['user']>(session ? 'loading' : null);
  const [busy, setBusy] = useState(false);
  const [visit, setVisit] = useState<Visit>({
    page: { number: 0, signedOut: false },
    owner: undefined,
    oldCopy: false,
  });
  // What the news said until now. Null before the first answer.
  const [access, setAccess] = useState<Access | null>(null);
  const request = useRef<AbortController>(null);

  const check = useCallback(async (from: SessionApi) => {
    request.current?.abort();
    const { signal } = (request.current = new AbortController());
    try {
      const found = await from.getMe(signal);
      if (signal.aborted) return;
      setVisit((last) => visitAfterAnswer(last, found?.name ?? null));
      setUser(found);
    } catch {
      if (signal.aborted) return;
      // A 401 of the news in the meantime already gave the answer.
      setUser((last) => (last === null ? null : 'failed'));
    }
    setBusy(false);
  }, []);

  useEffect(() => {
    if (!session) return;

    // The back button can bring back an old copy of the page, from before the sign-in or sign-out.
    function checkOldCopy(event: PageTransitionEvent) {
      if (!event.persisted || !session) return;
      setVisit((last) => ({ ...last, oldCopy: true }));
      setBusy(false);
      setUser('loading');
      void check(session);
    }

    void check(session);
    window.addEventListener('pageshow', checkOldCopy);
    return () => {
      request.current?.abort();
      window.removeEventListener('pageshow', checkOldCopy);
    };
  }, [session, check]);

  const { page } = visit;
  const api = useMemo(() => {
    if (page.signedOut) return SIGNED_OUT_API;
    return watchSignIn(newsApi, (next) => {
      setAccess((last) => accessAfterAnswer(last, next));
      if (next !== 'sign-in') return;
      setVisit((last) => ({ ...last, owner: null }));
      setUser(null);
    });
  }, [newsApi, page]);

  function retry() {
    if (!session || busy) return;
    setBusy(true);
    void check(session);
  }

  async function signOut() {
    if (!session || busy) return;
    setBusy(true);
    onNotice(null);
    try {
      const next = await session.signOut();
      setVisit((last) => newVisit(last, null));
      if (next !== null) {
        // "Sair" stays off until the new page opens.
        openPage(next);
        return;
      }
      setUser(null);
    } catch {
      onNotice('Não foi possível sair. Tenta de novo.');
    }
    setBusy(false);
  }

  // Without a session, news that we can read is open to everybody.
  const needsSignIn =
    session === null || page.signedOut || access === 'sign-in' || access === 'unknown';

  return { user, needsSignIn, busy, retry, signOut, api, visit: page.number };
}
