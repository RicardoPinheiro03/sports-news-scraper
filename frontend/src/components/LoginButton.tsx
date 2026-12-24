interface Props {
  /** Null while there is no backend to sign in to. */
  signInUrl: string | null;
  onUnavailable: () => void;
}

export function LoginButton({ signInUrl, onUnavailable }: Props) {
  if (signInUrl === null) {
    return (
      <button type="button" className="button" onClick={onUnavailable}>
        Entrar
      </button>
    );
  }
  return (
    <a className="button" href={signInUrl}>
      Entrar
    </a>
  );
}
