import type { AccountState } from '../account';
import { LoginButton } from './LoginButton';

interface Props {
  /** Null while there is no backend to sign in to. */
  signInUrl: string | null;
  account: AccountState;
  /** Shows a message in the header. Null removes it. */
  onNotice: (text: string | null) => void;
}

/** The end of the header: "Entrar" when it is needed, or the name of the user and "Sair". */
export function Account({ signInUrl, account, onNotice }: Props) {
  const { user, needsSignIn, busy, retry, signOut } = account;

  if (user === 'loading' || (user === null && !needsSignIn)) {
    return (
      <span className="button account-unknown" aria-hidden="true">
        Entrar
      </span>
    );
  }
  if (user === 'failed') {
    return (
      <div className="account">
        <button type="button" className="button" aria-disabled={busy} onClick={retry}>
          Tentar de novo<span className="hidden"> carregar a conta</span>
        </button>
      </div>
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
      <button type="button" className="button" aria-disabled={busy} onClick={signOut}>
        Sair
      </button>
    </div>
  );
}
