import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi } from 'vitest';
import { useAccount } from '../account';
import { useLists } from '../lists';
import type { SessionApi, User } from '../api/session';
import { NewsApiError, SignInRequiredError, type NewsApi } from '../api/types';
import { fakeApi } from '../test/articles';
import { Account } from './Account';

const LOGOUT = 'https://id.example/logout';

const fakeMe = (user: User | null = { name: 'Ana' }) =>
  vi.fn<SessionApi['getMe']>().mockResolvedValue(user);
const fakeSignOut = () => vi.fn<SessionApi['signOut']>().mockResolvedValue(LOGOUT);

interface HeaderProps {
  newsApi: NewsApi;
  signInUrl: string | null;
  session: SessionApi | null;
  openPage: (address: string) => void;
  onNotice: (text: string | null) => void;
}

/** Every request for the lists fails with this error. */
function failing(error: Error): NewsApi {
  const fail = async () => Promise.reject(error);
  return fakeApi({ listLeagues: fail, listClubs: fail });
}
const READABLE = fakeApi();
const CLOSED = failing(new SignInRequiredError());
const BROKEN = failing(new NewsApiError('broken'));

/** The account as the app uses it, with the lists as the news. */
function Header({ newsApi, signInUrl, session, openPage, onNotice }: HeaderProps) {
  const account = useAccount({ newsApi, session, openPage, onNotice });
  useLists(account.api);
  return <Account signInUrl={signInUrl} account={account} onNotice={onNotice} />;
}

function show(getMe = fakeMe(), signOut = fakeSignOut(), newsApi = READABLE) {
  const openPage = vi.fn<(address: string) => void>();
  const onNotice = vi.fn<(text: string | null) => void>();
  const session = { getMe, signOut };
  const view = render(
    <Header
      newsApi={newsApi}
      signInUrl="/sign-in"
      session={session}
      openPage={openPage}
      onNotice={onNotice}
    />,
  );
  return { ...view, getMe, signOut, openPage, onNotice };
}

const signOutButton = () => screen.findByRole('button', { name: 'Sair' });
const signInLink = () => screen.findByRole('link', { name: 'Entrar' });

function comeBack(persisted: boolean) {
  const event = Object.assign(new Event('pageshow'), { persisted });
  act(() => void window.dispatchEvent(event));
}

describe('Account', () => {
  it('shows neither button until the answer comes', async () => {
    let answer: (user: User) => void = () => undefined;
    show(vi.fn(async () => new Promise<User>((resolve) => (answer = resolve))));
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.queryByRole('button')).toBeNull();
    await act(async () => answer({ name: 'Ana' }));
    expect(screen.getByText('Ana')).toBeVisible();
    expect(await signOutButton()).toBeVisible();
    expect(screen.queryByText('Entrar')).toBeNull();
  });

  it.each([
    ['needs a sign-in', CLOSED],
    ['does not load', BROKEN],
  ])('shows "Entrar" when nobody is signed in and the news %s', async (_name, newsApi) => {
    show(fakeMe(null), fakeSignOut(), newsApi);
    expect(await signInLink()).toHaveAttribute('href', '/sign-in');
  });

  it('hides "Entrar" when everybody can read the news', async () => {
    const { getMe } = show(fakeMe(null));
    await waitFor(() => expect(getMe).toHaveBeenCalledOnce());
    await act(async () => undefined);
    expect(screen.queryByRole('link')).toBeNull();
    expect(screen.queryByRole('button')).toBeNull();
  });

  it('does not show "Entrar" before the first answer of the news', async () => {
    let answer: (error: Error) => void = () => undefined;
    const wait = new Promise<never>((_resolve, reject) => (answer = reject));
    const newsApi = fakeApi({ listLeagues: async () => wait, listClubs: async () => wait });
    show(fakeMe(null), fakeSignOut(), newsApi);
    await act(async () => undefined);
    expect(screen.queryByRole('link')).toBeNull();
    await act(async () => answer(new SignInRequiredError()));
    expect(await signInLink()).toBeVisible();
  });

  it.each([
    ['another error', new NewsApiError('broken'), false],
    ['a 401', new SignInRequiredError(), true],
  ])('believes one readable answer and %s', async (_name, error, visible) => {
    // The other list is readable, in both orders.
    for (const failed of ['listLeagues', 'listClubs']) {
      const { unmount } = show(
        fakeMe(null),
        fakeSignOut(),
        fakeApi({ [failed]: async () => Promise.reject(error) }),
      );
      await act(async () => undefined);
      expect(screen.queryAllByRole('link')).toHaveLength(visible ? 1 : 0);
      unmount();
    }
  });

  it('does not say that the user is signed out when the backend fails, and can ask again', async () => {
    let answer: (user: User) => void = () => undefined;
    const getMe = fakeMe()
      .mockRejectedValueOnce(new NewsApiError('broken'))
      .mockRejectedValueOnce(new NewsApiError('still broken'))
      .mockImplementationOnce(async () => new Promise<User>((resolve) => (answer = resolve)));
    show(getMe);
    const retry = await screen.findByRole('button', {
      name: /^Tentar de novo\s*carregar a conta$/,
    });
    expect(screen.queryByText('Entrar')).toBeNull();

    await userEvent.click(retry);
    await waitFor(() => expect(retry).toHaveAttribute('aria-disabled', 'false'));
    expect(screen.queryByText('Entrar')).toBeNull();

    await userEvent.dblClick(retry);
    expect(retry).toHaveAttribute('aria-disabled', 'true');
    expect(retry).toHaveFocus();
    expect(getMe).toHaveBeenCalledTimes(3);
    await act(async () => answer({ name: 'Ana' }));
    expect(screen.getByText('Ana')).toBeVisible();
    expect(await signOutButton()).toHaveAttribute('aria-disabled', 'false');
    expect(retry).not.toBeInTheDocument();
  });

  it('shows "Entrar" when the answer after a failure is a 401', async () => {
    const getMe = fakeMe(null).mockRejectedValueOnce(new NewsApiError('broken'));
    show(getMe, fakeSignOut(), BROKEN);
    await userEvent.click(await screen.findByRole('button', { name: /Tentar de novo/ }));
    expect(await signInLink()).toBeVisible();
  });

  it('shows a name with HTML as text', async () => {
    const name = '<img src=x onerror="alert(1)">';
    show(fakeMe({ name }));
    expect(await screen.findByText(name)).toHaveAttribute('title', name);
    expect(document.querySelector('img')).toBeNull();
  });

  it('keeps nothing in the storage of the browser', async () => {
    show();
    await userEvent.click(await signOutButton());
    expect(localStorage).toHaveLength(0);
    expect(sessionStorage).toHaveLength(0);
  });

  it('signs out once after a double click, and then opens the given address', async () => {
    let answer: (address: string) => void = () => undefined;
    const signOut = fakeSignOut().mockImplementation(
      async () => new Promise<string>((resolve) => (answer = resolve)),
    );
    const { openPage } = show(fakeMe(), signOut);
    const button = await signOutButton();
    await userEvent.dblClick(button);
    expect(button).toHaveAttribute('aria-disabled', 'true');
    expect(button).toHaveFocus();
    expect(openPage).not.toHaveBeenCalled();
    await act(async () => answer(LOGOUT));
    expect(openPage).toHaveBeenCalledExactlyOnceWith(LOGOUT);
    // The page is still here until the browser opens the next one.
    await userEvent.click(button);
    expect(signOut).toHaveBeenCalledOnce();
  });

  it('works with the keyboard', async () => {
    const { openPage } = show();
    await signOutButton();
    await userEvent.tab();
    await userEvent.keyboard('{Enter}');
    expect(openPage).toHaveBeenCalledExactlyOnceWith(LOGOUT);
  });

  it('says that the sign-out failed, and can try again', async () => {
    const signOut = fakeSignOut().mockRejectedValueOnce(new NewsApiError('broken'));
    const { openPage, onNotice } = show(fakeMe(), signOut);
    const button = await signOutButton();
    await userEvent.click(button);
    expect(onNotice).toHaveBeenLastCalledWith('Não foi possível sair. Tenta de novo.');
    expect(openPage).not.toHaveBeenCalled();
    await userEvent.click(button);
    expect(onNotice).toHaveBeenLastCalledWith(null);
    expect(openPage).toHaveBeenCalledExactlyOnceWith(LOGOUT);
  });

  it('shows "Entrar" when the session was already over', async () => {
    const { openPage, onNotice } = show(fakeMe(), fakeSignOut().mockResolvedValue(null));
    await userEvent.click(await signOutButton());
    expect(await signInLink()).toBeVisible();
    expect(openPage).not.toHaveBeenCalled();
    expect(onNotice).not.toHaveBeenCalledWith(expect.any(String));
  });

  it('asks again when the back button shows an old copy of the page', async () => {
    const { getMe } = show(fakeMe(null).mockResolvedValueOnce({ name: 'Ana' }));
    await userEvent.click(await signOutButton());
    comeBack(true);
    expect(screen.queryByText('Ana')).toBeNull();
    expect(await signInLink()).toBeVisible();
    expect(getMe).toHaveBeenCalledTimes(2);
  });

  it('does not ask twice on a normal start', async () => {
    const { getMe } = show();
    comeBack(false);
    await signOutButton();
    expect(getMe).toHaveBeenCalledOnce();
  });

  it('stops the request when it leaves the page', async () => {
    const { getMe, unmount } = show();
    await waitFor(() => expect(getMe).toHaveBeenCalledOnce());
    unmount();
    expect(getMe.mock.calls[0]?.[0].aborted).toBe(true);
  });

  it('keeps the message of the demo, which has no backend', async () => {
    const onNotice = vi.fn<(text: string | null) => void>();
    render(
      <Header
        newsApi={READABLE}
        signInUrl={null}
        session={null}
        openPage={() => undefined}
        onNotice={onNotice}
      />,
    );
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(onNotice).toHaveBeenCalledWith(
      'Ainda não é possível entrar. As contas chegam com o servidor.',
    );
  });
});
