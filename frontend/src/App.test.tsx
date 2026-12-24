import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { act } from 'react';
import { describe, expect, it, vi } from 'vitest';
import { createDemoNewsApi } from './api/demo';
import type { SessionApi } from './api/session';
import {
  NewsApiError,
  SignInRequiredError,
  type Article,
  type ArticlePage,
  type FullArticle,
  type Named,
  type NewsApi,
} from './api/types';
import { App } from './App';
import { article, fakeApi, NOW } from './test/articles';

const clock = () => NOW;

function page(articles: Article[], nextCursor: string | null = null): ArticlePage {
  return { articles, nextCursor };
}

const signedOut = { session: null, openPage: () => undefined };

function show(listArticles: NewsApi['listArticles'], signInUrl: string | null = '/sign-in') {
  showApi(fakeApi({ listArticles }), signInUrl);
}

function showApi(api: NewsApi, signInUrl: string | null = '/sign-in') {
  render(<App {...signedOut} api={api} clock={clock} signInUrl={signInUrl} demo={false} />);
}

const fakeGet = () => vi.fn<NewsApi['getArticle']>();

const fakeList = () => vi.fn<NewsApi['listArticles']>();

describe('feed', () => {
  it('shows a loading message and then the news', async () => {
    show(
      fakeList().mockResolvedValue(
        page([article({ isPremium: null, opensIn: 'newspaper', clubs: ['porto'] })]),
      ),
    );
    expect(screen.getByText('A carregar notícias…')).toBeVisible();

    const row = await screen.findByRole('article');
    expect(within(row).getByText('11:30')).toBeVisible();
    expect(within(row).getByText('Record')).toBeVisible();
    expect(within(row).getByText('FC Porto')).toBeVisible();
    expect(within(row).queryByText('Só para assinantes')).toBeNull();
    const link = within(row).getByRole('link', { name: /Título de teste/ });
    expect(link).toHaveAttribute('href', 'https://www.record.pt/teste');
    expect(link).toHaveAttribute('rel', 'noopener noreferrer');
    expect(screen.queryByText('A carregar notícias…')).toBeNull();
  });

  it('marks a premium article', async () => {
    show(fakeList().mockResolvedValue(page([article({ isPremium: true })])));
    expect(await screen.findByText('Só para assinantes')).toBeVisible();
  });

  it('shows a title with HTML as text', async () => {
    const title = '<img src=x onerror="alert(1)"> Golo';
    show(fakeList().mockResolvedValue(page([article({ title })])));
    expect(await screen.findByText(title)).toBeVisible();
    expect(document.querySelector('img')).toBeNull();
  });

  it('does not open an unsafe link', async () => {
    const unsafe = article({ opensIn: 'newspaper', url: 'javascript:alert(1)' });
    show(fakeList().mockResolvedValue(page([unsafe])));
    const row = await screen.findByRole('article');
    expect(within(row).queryByRole('link')).toBeNull();
    expect(within(row).getByText('Ligação indisponível')).toBeVisible();
  });

  it('says when there is no news', async () => {
    show(fakeList().mockResolvedValue(page([])));
    expect(await screen.findByText(/Ainda não há notícias aqui/)).toBeVisible();
  });

  it('loads the next page and shows a repeated article once', async () => {
    const list = fakeList()
      .mockResolvedValueOnce(page([article({ id: 1 }), article({ id: 2 })], 'next'))
      .mockResolvedValueOnce(page([article({ id: 2 }), article({ id: 3 })]));
    show(list);
    await userEvent.click(await screen.findByRole('button', { name: 'Mostrar mais' }));
    await waitFor(() => expect(screen.getAllByRole('article')).toHaveLength(3));
    expect(list.mock.calls[1]?.[1]).toBe('next');
    expect(screen.queryByRole('button', { name: 'Mostrar mais' })).toBeNull();
  });

  it('shows an error and can try again', async () => {
    show(
      fakeList()
        .mockRejectedValueOnce(new NewsApiError('broken'))
        .mockResolvedValueOnce(page([article()])),
    );
    await userEvent.click(await screen.findByRole('button', { name: 'Tentar de novo' }));
    expect(await screen.findByRole('article')).toBeVisible();
    expect(screen.queryByText(/Não foi possível/)).toBeNull();
  });

  it('keeps the news when the next page fails, and tries the same page again', async () => {
    const list = fakeList()
      .mockResolvedValueOnce(page([article({ id: 1 })], 'next'))
      .mockRejectedValueOnce(new NewsApiError('broken'))
      .mockResolvedValueOnce(page([article({ id: 2 })]));
    show(list);
    await userEvent.click(await screen.findByRole('button', { name: 'Mostrar mais' }));
    const retry = await screen.findByRole('button', { name: 'Tentar de novo' });
    expect(screen.getAllByRole('article')).toHaveLength(1);
    await userEvent.click(retry);
    await waitFor(() => expect(screen.getAllByRole('article')).toHaveLength(2));
    expect(list.mock.calls[2]?.[1]).toBe('next');
  });

  it('asks for a sign-in when the backend wants one', async () => {
    show(fakeList().mockRejectedValue(new SignInRequiredError()));
    expect(await screen.findByText(/carrega em Entrar/)).toBeVisible();
    expect(screen.queryByRole('button', { name: 'Tentar de novo' })).toBeNull();
  });
});

describe('menu', () => {
  const showDemo = () => showApi(createDemoNewsApi(clock));

  it('has the three big clubs and the leagues', async () => {
    showDemo();
    await screen.findByRole('region', { name: 'Competições' });
    const names = (title: string) =>
      within(screen.getByRole('region', { name: title }))
        .getAllByRole('link')
        .map((link) => link.textContent);
    expect(names('Clubes')).toEqual(['Todas', 'Benfica', 'FC Porto', 'Sporting']);
    expect(names('Competições')).toEqual([
      'Primeira Liga',
      'Segunda Liga',
      'Taça de Portugal',
      'Liga dos Campeões',
      'Liga Europa',
    ]);
  });

  it('shows only the news of the selected club', async () => {
    showDemo();
    await userEvent.click(screen.getByRole('link', { name: 'Benfica' }));
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Benfica');
    expect(screen.getByRole('link', { name: 'Benfica' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('link', { name: 'Todas' })).not.toHaveAttribute('aria-current');
    expect(window.location.search).toBe('?clube=benfica');
    expect(document.title).toBe('Benfica | Notícias da Bola');
    for (const row of await screen.findAllByRole('article')) {
      expect(within(row).getByText('Benfica')).toBeVisible();
    }
  });

  it('starts with the league in the address', async () => {
    window.history.replaceState(null, '', '/?liga=segunda-liga');
    showDemo();
    expect(await screen.findAllByRole('article')).toHaveLength(2);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Segunda Liga');
    expect(document.title).toBe('Segunda Liga | Notícias da Bola');
  });

  it('follows the back button', () => {
    window.history.replaceState(null, '', '/?clube=porto');
    showDemo();
    act(() => {
      window.history.replaceState(null, '', '/');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Todas as notícias');
  });

  it('ignores a slow answer for the previous club', async () => {
    let answerBenfica: (value: ArticlePage) => void = () => undefined;
    window.history.replaceState(null, '', '/?clube=benfica');
    show(async (filter) =>
      filter.kind === 'club' && filter.id === 'benfica'
        ? new Promise<ArticlePage>((resolve) => (answerBenfica = resolve))
        : page([article({ title: 'Notícia do Porto' })]),
    );
    await userEvent.click(screen.getByRole('link', { name: 'FC Porto' }));
    await screen.findByText('Notícia do Porto');
    await act(async () => answerBenfica(page([article({ title: 'Notícia do Benfica' })])));
    expect(screen.queryByText('Notícia do Benfica')).toBeNull();
    expect(screen.getByText('Notícia do Porto')).toBeVisible();
  });
});

describe('lists of the API', () => {
  const h1 = () => screen.getByRole('heading', { level: 1 });
  const all = { kind: 'all' };
  const news = () => fakeList().mockResolvedValue(page([article({ clubs: ['braga'] })]));

  it('shows the name of a club that is not in the menu', async () => {
    showApi(fakeApi({ listArticles: news() }));
    expect(await screen.findByText('Braga')).toBeVisible();
    expect(screen.queryByRole('link', { name: 'Braga' })).toBeNull();
  });

  it('waits for the leagues before it asks for the news of a league', async () => {
    window.history.replaceState(null, '', '/?liga=liga-europa');
    let answer: (leagues: Named[]) => void = () => undefined;
    const listArticles = news();
    const listLeagues = () => new Promise<Named[]>((resolve) => (answer = resolve));
    showApi(fakeApi({ listArticles, listLeagues }));
    expect(screen.getByText('A carregar notícias…')).toBeVisible();
    expect(h1()).toHaveTextContent(/^Notícias$/);
    await act(async () => undefined);
    expect(listArticles).not.toHaveBeenCalled();

    await act(async () => answer([{ id: 'liga-europa', name: 'Liga Europa' }]));
    expect(await screen.findByRole('article')).toBeVisible();
    expect(h1()).toHaveTextContent('Liga Europa');
    expect(screen.getByRole('link', { name: 'Liga Europa' })).toHaveAttribute(
      'aria-current',
      'page',
    );
    expect(listArticles.mock.calls.map(([filter]) => filter)).toEqual([
      { kind: 'league', id: 'liga-europa' },
    ]);
  });

  it('does not wait for the leagues without a league, and asks only once', async () => {
    let answer: (leagues: Named[]) => void = () => undefined;
    const listArticles = news();
    const listLeagues = () => new Promise<Named[]>((resolve) => (answer = resolve));
    showApi(fakeApi({ listArticles, listLeagues }));
    expect(await screen.findByRole('article')).toBeVisible();
    await act(async () => answer([{ id: 'liga-europa', name: 'Liga Europa' }]));
    expect(screen.getByRole('link', { name: 'Liga Europa' })).toBeVisible();
    expect(listArticles).toHaveBeenCalledOnce();
  });

  it('shows all news for an unknown league, without asking for that league', async () => {
    window.history.replaceState(null, '', '/?liga=desconhecida');
    const listArticles = news();
    showApi(fakeApi({ listArticles }));
    expect(await screen.findByRole('article')).toBeVisible();
    expect(h1()).toHaveTextContent('Todas as notícias');
    expect(screen.getByRole('link', { name: 'Todas' })).toHaveAttribute('aria-current', 'page');
    expect(listArticles.mock.calls.map(([filter]) => filter)).toEqual([all]);
  });

  it.each(['/', '/?liga=liga-europa'])('works at %s when the lists fail', async (address) => {
    window.history.replaceState(null, '', address);
    const broken = async () => Promise.reject(new NewsApiError('broken'));
    const listArticles = news();
    showApi(fakeApi({ listArticles, listLeagues: broken, listClubs: broken }));
    expect(await screen.findByRole('article')).toBeVisible();
    expect(screen.getByText('braga')).toBeVisible();
    expect(screen.queryByRole('region', { name: 'Competições' })).toBeNull();
    expect(screen.queryByText(/Não foi possível/)).toBeNull();
    expect(listArticles.mock.calls.map(([filter]) => filter)).toEqual([all]);
  });

  it('asks for a sign-in only once when every request wants one', async () => {
    window.history.replaceState(null, '', '/?liga=liga-europa');
    const signIn = async () => Promise.reject(new SignInRequiredError());
    showApi(fakeApi({ listArticles: signIn, listLeagues: signIn, listClubs: signIn }));
    expect(await screen.findAllByText(/carrega em Entrar/)).toHaveLength(1);
  });

  it('goes back from an article to a league that is not known yet', async () => {
    window.history.replaceState({ from: '?liga=liga-europa' }, '', '/artigo/7');
    showApi(
      fakeApi({
        getArticle: fakeGet().mockResolvedValue({ ...article(), content: null }),
        listLeagues: () => new Promise(() => undefined),
      }),
    );
    await screen.findByRole('heading', { level: 1 });
    expect(screen.getByRole('link', { name: 'Voltar às notícias' })).toHaveAttribute(
      'href',
      '/?liga=liga-europa',
    );
  });
});

describe('login button', () => {
  it('goes to the sign-in page', async () => {
    show(fakeList().mockResolvedValue(page([])), '/sign-in');
    expect(screen.getByRole('link', { name: 'Entrar' })).toHaveAttribute('href', '/sign-in');
    await screen.findByText(/Ainda não há notícias/);
  });

  it('says that sign-in is not ready when there is no backend', async () => {
    show(fakeList().mockResolvedValue(page([])), null);
    await userEvent.click(screen.getByRole('button', { name: 'Entrar' }));
    expect(screen.getByText(/Ainda não é possível entrar/)).toBeVisible();
  });
});

describe('account', () => {
  function showAccount(session: SessionApi | null) {
    const api = fakeApi({ listArticles: fakeList().mockResolvedValue(page([article()])) });
    const openPage = vi.fn<(address: string) => void>();
    render(
      <App
        api={api}
        clock={clock}
        signInUrl="/sign-in"
        session={session}
        openPage={openPage}
        demo={false}
      />,
    );
    return openPage;
  }

  // The feed has a status area too.
  const headerStatus = () => within(screen.getByRole('banner')).getByRole('status');

  it('says that the sign-in failed, and cleans the address', async () => {
    const state = { from: 'x' };
    window.history.replaceState(state, '', '/?signin=failed&clube=porto#topo');
    const entries = window.history.length;
    showAccount(null);
    expect(headerStatus()).toHaveTextContent('Não foi possível entrar. Tenta de novo.');
    expect(window.location.search).toBe('?clube=porto');
    expect(window.location.hash).toBe('#topo');
    expect(window.history.state).toEqual(state);
    expect(window.history.length).toBe(entries);
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('FC Porto');
    await screen.findByRole('article');
    expect(headerStatus()).toHaveTextContent('Não foi possível entrar.');
  });

  it.each(['/?clube=porto', '/?signin=ok&clube=porto'])(
    'shows no message and keeps the address %s',
    async (address) => {
      window.history.replaceState(null, '', address);
      showAccount(null);
      expect(headerStatus()).toBeEmptyDOMElement();
      expect(window.location.pathname + window.location.search).toBe(address);
      await screen.findByRole('article');
    },
  );

  it('shows a failed sign-out in the header, and removes the message on the next try', async () => {
    const signOut = vi
      .fn<SessionApi['signOut']>()
      .mockRejectedValueOnce(new NewsApiError('broken'))
      .mockResolvedValueOnce('https://id.example/out');
    const openPage = showAccount({ getMe: async () => ({ name: 'Ana' }), signOut });
    const button = await screen.findByRole('button', { name: 'Sair' });
    await userEvent.click(button);
    expect(headerStatus()).toHaveTextContent('Não foi possível sair. Tenta de novo.');
    await userEvent.click(button);
    expect(headerStatus()).toBeEmptyDOMElement();
    expect(openPage).toHaveBeenCalledExactlyOnceWith('https://id.example/out');
  });
});

describe('news of the user', () => {
  const ANA = { name: 'Ana' };
  const signInText = () => screen.findByText(/carrega em Entrar/);
  const signInLink = () => within(screen.getByRole('banner')).queryByRole('link');
  const signOutButton = () => screen.findByRole('button', { name: 'Sair' });

  const fakeMe = () => vi.fn<SessionApi['getMe']>().mockResolvedValue(ANA);

  function showUser(api: NewsApi, session: Partial<SessionApi> = {}) {
    const openPage = vi.fn<(address: string) => void>();
    render(
      <App
        api={api}
        clock={clock}
        signInUrl="/sign-in"
        session={{ getMe: fakeMe(), signOut: async () => null, ...session }}
        openPage={openPage}
        demo={false}
      />,
    );
    return openPage;
  }

  /** The browser shows an old copy of the page. */
  const comeBack = async () =>
    act(
      async () =>
        void window.dispatchEvent(Object.assign(new Event('pageshow'), { persisted: true })),
    );

  it('shows "Entrar" when the session ends while the app is open', async () => {
    const listArticles = fakeList()
      .mockResolvedValueOnce(page([article({ title: 'Primeira' })], 'next'))
      .mockRejectedValue(new SignInRequiredError());
    showUser(fakeApi({ listArticles }));
    await signOutButton();
    await userEvent.click(await screen.findByRole('button', { name: 'Mostrar mais' }));
    expect(await signInText()).toBeVisible();
    expect(signInLink()).toHaveAccessibleName('Entrar');
    expect(screen.queryByText('Ana')).toBeNull();
    // The reader keeps what was already there, and nothing asks again and again.
    expect(screen.getByText('Primeira')).toBeVisible();
    expect(listArticles).toHaveBeenCalledTimes(2);
  });

  it('shows "Entrar" when an article gets a 401', async () => {
    const getArticle = fakeGet().mockRejectedValue(new SignInRequiredError());
    showUser(
      fakeApi({ listArticles: fakeList().mockResolvedValue(page([article()])), getArticle }),
    );
    await signOutButton();
    await userEvent.click(await screen.findByRole('link', { name: 'Título de teste' }));
    expect(await signInText()).toBeVisible();
    expect(signInLink()).toHaveAccessibleName('Entrar');
  });

  it('keeps the name after another error of the news', async () => {
    showUser(fakeApi({ listArticles: fakeList().mockRejectedValue(new NewsApiError('broken')) }));
    await signOutButton();
    expect(await screen.findByText(/Não foi possível carregar/)).toBeVisible();
    expect(screen.getByText('Ana')).toBeVisible();
  });

  it('believes a 401 of the news more than a failure of the account', async () => {
    let fail: (error: Error) => void = () => undefined;
    const getMe = async () => new Promise<null>((_resolve, reject) => (fail = reject));
    showUser(fakeApi({ listArticles: fakeList().mockRejectedValue(new SignInRequiredError()) }), {
      getMe,
    });
    await signInText();
    await act(async () => fail(new NewsApiError('broken')));
    expect(signInLink()).toHaveAccessibleName('Entrar');
  });

  it.each([
    ['works', 'https://id.example/out'],
    ['ends with a 401', null],
  ])('removes the news when the sign-out %s', async (_name, answer) => {
    window.history.replaceState(null, '', '/?liga=liga-europa');
    const listArticles = fakeList().mockResolvedValue(page([article()]));
    const openPage = showUser(fakeApi({ listArticles }), { signOut: async () => answer });
    await screen.findByRole('article');
    await userEvent.click(await signOutButton());
    expect(await signInText()).toBeVisible();
    expect(screen.queryByRole('article')).toBeNull();
    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Liga Europa');
    expect(listArticles).toHaveBeenCalledOnce();
    expect(openPage).toHaveBeenCalledTimes(answer === null ? 0 : 1);

    // The menu must not bring the news back.
    await userEvent.click(screen.getByRole('link', { name: 'Benfica' }));
    expect(await signInText()).toBeVisible();
    expect(listArticles).toHaveBeenCalledOnce();
  });

  it('removes an open article after the sign-out', async () => {
    window.history.replaceState(null, '', '/artigo/7');
    const text: FullArticle = {
      ...article({ title: 'Só para a Ana' }),
      content: [{ type: 'paragraph', text: 'O texto da notícia.' }],
    };
    showUser(fakeApi({ getArticle: fakeGet().mockResolvedValue(text) }));
    await screen.findByText('O texto da notícia.');
    await userEvent.click(await signOutButton());
    expect(await signInText()).toBeVisible();
    expect(screen.queryByText('O texto da notícia.')).toBeNull();
    expect(document.title).not.toContain('Só para a Ana');
  });

  it('keeps the news when the sign-out fails', async () => {
    showUser(fakeApi({ listArticles: fakeList().mockResolvedValue(page([article()])) }), {
      signOut: async () => Promise.reject(new NewsApiError('broken')),
    });
    await screen.findByRole('article');
    await userEvent.click(await signOutButton());
    await screen.findByText(/Não foi possível sair/);
    expect(screen.getByRole('article')).toBeVisible();
  });

  it('loads the news again when an old copy of the page comes back after a sign-in', async () => {
    window.history.replaceState(null, '', '/?liga=liga-europa');
    const refuse = async () => Promise.reject(new SignInRequiredError());
    const listArticles = fakeList()
      .mockRejectedValueOnce(new SignInRequiredError())
      .mockResolvedValue(page([article({ title: 'Notícia nova' })]));
    const listLeagues = vi
      .fn<NewsApi['listLeagues']>(async () => [{ id: 'liga-europa', name: 'Liga Europa' }])
      .mockImplementationOnce(refuse);
    showUser(fakeApi({ listArticles, listLeagues }), {
      getMe: fakeMe().mockResolvedValueOnce(null),
    });
    await signInText();
    await comeBack();
    expect(await screen.findByText('Notícia nova')).toBeVisible();
    expect(screen.getByText('Ana')).toBeVisible();
    // It waits for the leagues, and does not ask for all news first.
    expect(listArticles.mock.calls.map(([filter]) => filter)).toEqual([
      { kind: 'all' },
      { kind: 'league', id: 'liga-europa' },
    ]);
  });

  it('loads the news again after a sign-out and a new sign-in', async () => {
    const listArticles = fakeList().mockResolvedValue(page([article()]));
    showUser(fakeApi({ listArticles }), { signOut: async () => 'https://id.example/out' });
    await screen.findByRole('article');
    await userEvent.click(await signOutButton());
    await signInText();
    await comeBack();
    expect(await screen.findByRole('article')).toBeVisible();
    expect(listArticles).toHaveBeenCalledTimes(2);
  });

  it.each([
    ['another user', { name: 'Rui' }, 2],
    ['the same user', ANA, 1],
  ])('comes back with %s', async (_name, user, requests) => {
    const listArticles = fakeList().mockResolvedValue(page([article()]));
    showUser(fakeApi({ listArticles }), {
      getMe: vi.fn<SessionApi['getMe']>().mockResolvedValue(user).mockResolvedValueOnce(ANA),
    });
    await signOutButton();
    await screen.findByRole('article');
    await comeBack();
    expect(await screen.findByText(user.name)).toBeVisible();
    await screen.findByRole('article');
    expect(listArticles).toHaveBeenCalledTimes(requests);
  });

  it('removes the news when an old copy comes back and nobody is signed in', async () => {
    const listArticles = fakeList().mockResolvedValue(page([article()]));
    showUser(fakeApi({ listArticles }), {
      getMe: vi.fn<SessionApi['getMe']>().mockResolvedValue(null).mockResolvedValueOnce(ANA),
    });
    await signOutButton();
    await screen.findByRole('article');
    await comeBack();
    expect(await signInText()).toBeVisible();
    expect(screen.queryByRole('article')).toBeNull();
  });

  it('loads the news again when the first copy never knew its user', async () => {
    const listArticles = fakeList().mockResolvedValue(page([article()]));
    showUser(fakeApi({ listArticles }), {
      getMe: fakeMe().mockRejectedValueOnce(new NewsApiError('broken')),
    });
    await screen.findByRole('button', { name: /Tentar de novo/ });
    await comeBack();
    await signOutButton();
    await waitFor(() => expect(listArticles).toHaveBeenCalledTimes(2));
  });
});

describe('article address', () => {
  const full: FullArticle = {
    ...article({ id: 7, title: 'Uma notícia livre', clubs: ['porto'] }),
    content: [{ type: 'paragraph', text: 'O texto da notícia.' }],
  };

  function showWith(getArticle = fakeGet().mockResolvedValue(full)) {
    const listArticles = fakeList().mockResolvedValue(page([full]));
    showApi(fakeApi({ listArticles, getArticle }), null);
    return getArticle;
  }

  const open = async () =>
    userEvent.click(await screen.findByRole('link', { name: 'Uma notícia livre' }));
  const h1 = () => screen.getByRole('heading', { level: 1 });

  it('opens a free article, with focus on its title and at the top', async () => {
    window.history.replaceState(null, '', '/?clube=porto');
    const get = showWith();
    vi.mocked(window.scrollTo).mockClear();
    await open();
    expect(await screen.findByText('O texto da notícia.')).toBeVisible();
    expect(window.location.pathname).toBe('/artigo/7');
    expect(get.mock.calls[0]?.[0]).toBe(7);
    expect(h1()).toHaveTextContent('Uma notícia livre');
    expect(h1()).toHaveFocus();
    expect(document.title).toBe('Uma notícia livre | Notícias da Bola');
    expect(window.scrollTo).toHaveBeenCalledWith(0, 0);
    expect(screen.getByRole('link', { name: 'FC Porto' })).toHaveAttribute('aria-current', 'page');
  });

  it('goes back to the same filter with the link of the page', async () => {
    window.history.replaceState(null, '', '/?clube=porto');
    showWith();
    await open();
    const back = screen.getByRole('link', { name: 'Voltar às notícias' });
    expect(back).toHaveAttribute('href', '/?clube=porto');
    await userEvent.click(back);
    expect(window.location.search).toBe('?clube=porto');
    expect(h1()).toHaveTextContent('FC Porto');
    expect(document.title).toBe('FC Porto | Notícias da Bola');
    await screen.findByRole('article');
  });

  it('follows the back and forward buttons of the browser', async () => {
    window.history.replaceState(null, '', '/?liga=liga-europa');
    showWith();
    await open();
    await screen.findByText('O texto da notícia.');
    act(() => window.history.back());
    await waitFor(() => expect(h1()).toHaveTextContent('Liga Europa'));
    act(() => window.history.forward());
    await waitFor(() => expect(h1()).toHaveTextContent('Uma notícia livre'));
    expect(screen.getByRole('link', { name: 'Voltar às notícias' })).toHaveAttribute(
      'href',
      '/?liga=liga-europa',
    );
  });

  it('leaves the article when a filter is chosen, also the previous one', async () => {
    showWith();
    await open();
    await userEvent.click(screen.getByRole('link', { name: 'Todas' }));
    expect(window.location.pathname).toBe('/');
    expect(h1()).toHaveTextContent('Todas as notícias');
    await screen.findByRole('article');
  });

  it('loads the article of the address, and goes back to all news', async () => {
    window.history.replaceState(null, '', '/artigo/7');
    const get = showWith();
    expect(await screen.findByText('O texto da notícia.')).toBeVisible();
    expect(get.mock.calls[0]?.[0]).toBe(7);
    expect(screen.getByRole('link', { name: 'Voltar às notícias' })).toHaveAttribute('href', '/');
  });

  it.each([
    '/artigo',
    '/artigo/',
    '/artigo/abc',
    '/artigo/0',
    '/artigo/1/2',
    '/artigo/99999999999999999999',
  ])('says that %s does not exist, without asking the API', (address) => {
    window.history.replaceState(null, '', address);
    const get = showWith();
    expect(h1()).toHaveTextContent('Notícia não encontrada');
    expect(get).not.toHaveBeenCalled();
  });
});
