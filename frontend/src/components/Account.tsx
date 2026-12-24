import { useEffect, useState } from 'react';
import type { SessionApi, User } from '../api/session';
import { LoginButton } from './LoginButton';

interface Props {
  /** Null while there is no backend to sign in to. */
  signInUrl: string | null;
  session: SessionApi | null;
  /** Leaves the app for another address. */
  openPage: (address: string) => void;
  /** Shows a message in the header. Null removes it. */
  onNotice: (text: string | null) => void;
}

/** The end of the header: "Entrar", or the name of the user and "Sair". */
export function Account({ signInUrl, session, openPage, onNotice }: Props) {
  /** Undefined until the backend answers. */
  const [user, setUser] = useState<User | null | undefined>(session ? undefined : null);
  const [leaving, setLeaving] = useState(false);

  useEffect(() => {
    if (!session) return;
    let controller = new AbortController();

    async function check(api: SessionApi) {
      controller.abort();
      controller = new AbortController();
      const { signal } = controller;
      // Without an answer, "Entrar" still gives the user a way in.
      const found = await api.getMe(signal).catch(() => null);
      if (!signal.aborted) setUser(found);
    }

    // The back button can bring back an old copy of the page, from before the sign-in or sign-out.
    function checkOldCopy(event: PageTransitionEvent) {
      if (!event.persisted || !session) return;
      setLeaving(false);
      setUser(undefined);
      void check(session);
    }

    void check(session);
    window.addEventListener('pageshow', checkOldCopy);
    return () => {
      controller.abort();
      window.removeEventListener('pageshow', checkOldCopy);
    };
  }, [session]);

  async function signOut() {
    if (!session || leaving) return;
    setLeaving(true);
    onNotice(null);
    try {
      const next = await session.signOut();
      if (next !== null) {
        // "Sair" stays off until the new page opens.
        openPage(next);
        return;
      }
      setUser(null);
    } catch {
      onNotice('Não foi possível sair. Tenta de novo.');
    }
    setLeaving(false);
  }

  if (user === undefined) {
    return (
      <span className="button account-unknown" aria-hidden="true">
        Entrar
      </span>
    );
  }
  if (user === null) {
    return (
      <LoginButton
        signInUrl={signInUrl}
        onUnavailable={() =>
          onNotice('Ainda não é possível entrar. As contas chegam com o servidor.')
        }
      />
    );
  }
  return (
    <div className="account">
      <bdi className="account-name" title={user.name}>
        {user.name}
      </bdi>
      {/* `disabled` would take the keyboard focus away. */}
      <button type="button" className="button" aria-disabled={leaving} onClick={signOut}>
        Sair
      </button>
    </div>
  );
}
