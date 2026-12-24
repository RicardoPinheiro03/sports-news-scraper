import { useEffect, useMemo, useState } from 'react';
import { useAccount } from './account';
import type { SessionApi } from './api/session';
import type { Filter, NewsApi } from './api/types';
import { APP_NAME } from './appName';
import { Account } from './components/Account';
import { ArticlePage } from './components/ArticlePage';
import { Feed } from './components/Feed';
import { Menu } from './components/Menu';
import { createFeedMemory } from './feedMemory';
import { filterFromSearch, filterName, filterToHref, knownFilter } from './filters';
import { ClubsContext, useLists } from './lists';
import { articleHref, OpenArticleContext } from './navigation';

interface Props {
  api: NewsApi;
  clock: () => Date;
  signInUrl: string | null;
  /** Null when there is no backend. */
  session: SessionApi | null;
  /** Leaves the app for another address. */
  openPage: (address: string) => void;
  /** True when the news is made up. */
  demo: boolean;
}

/** What the page shows. On an article, `filter` is the feed that the reader came from. */
type View =
  { page: 'feed'; filter: Filter } | { page: 'article'; filter: Filter; id: number | null };

/** The history entry of an article keeps the query of the feed in `from`. */
function viewFromAddress(): View {
  const { pathname, search } = window.location;
  if (!/^\/artigo(\/|$)/.test(pathname)) return { page: 'feed', filter: filterFromSearch(search) };
  const state = window.history.state as { from?: unknown } | null;
  const from = typeof state?.from === 'string' ? state.from : '';
  const id = Number(/^\/artigo\/([1-9]\d*)\/?$/.exec(pathname)?.[1]);
  return {
    page: 'article',
    filter: filterFromSearch(from),
    id: Number.isSafeInteger(id) ? id : null,
  };
}

/** After a sign-in that did not work, the backend opens `/?signin=failed`. */
const signInFailed = () =>
  new URLSearchParams(window.location.search).get('signin') === 'failed'
    ? 'Não foi possível entrar. Tenta de novo.'
    : null;

export function App({ api: newsApi, clock, signInUrl, session, openPage, demo }: Props) {
  const [view, setView] = useState(viewFromAddress);
  const [notice, setNotice] = useState(signInFailed);
  const account = useAccount({ newsApi, session, openPage, onNotice: setNotice });
  const { api, visit } = account;
  // `api` is a new object for a new user, so the kept news of the last user are gone too.
  const memory = useMemo(() => api && createFeedMemory(), [api]);
  const { leagues, clubs } = useLists(api);
  // Null while a league in the address waits for the list of leagues.
  const known = knownFilter(view.filter, leagues);
  const filter = known ?? view.filter;
  const title = known ? filterName(known, leagues) : 'Notícias';

  useEffect(() => {
    // A reload must not show the old message again.
    if (signInFailed() === null) return;
    const address = new URL(window.location.href);
    address.searchParams.delete('signin');
    window.history.replaceState(window.history.state, '', address);
  }, []);

  useEffect(() => {
    // The app sets the position itself: the browser would do it before the news are there.
    window.history.scrollRestoration = 'manual';
    const followAddress = () => {
      setView(viewFromAddress());
      window.scrollTo(0, 0);
    };
    window.addEventListener('popstate', followAddress);
    return () => window.removeEventListener('popstate', followAddress);
  }, []);

  useEffect(() => {
    // The article page sets its own title.
    if (view.page === 'feed') document.title = `${title} | ${APP_NAME}`;
  }, [view.page, title]);

  function go(href: string, state: { from: string } | null) {
    window.history.pushState(state, '', href);
    setView(viewFromAddress());
    window.scrollTo(0, 0);
  }

  function select(next: Filter) {
    const href = filterToHref(next);
    if (view.page === 'feed' && href === filterToHref(filter)) return;
    memory.forgetNews();
    go(href, null);
  }

  function openArticle(id: number) {
    memory.keepPlace(filterToHref(filter), { articleId: id, scrollY: window.scrollY });
    // `/?clube=porto` gives `?clube=porto`, and `/` gives an empty query.
    go(articleHref(id), { from: filterToHref(filter).slice(1) });
  }

  return (
    <>
      <header>
        <div className="bar">
          <p className="brand">{APP_NAME}</p>
          <Account signInUrl={signInUrl} account={account} onNotice={setNotice} />
        </div>
        <div role="status">{notice !== null && <p className="notice">{notice}</p>}</div>
      </header>
      {demo && (
        <aside className="notice">Versão de demonstração: as notícias são inventadas.</aside>
      )}
      <div className="page">
        <Menu leagues={leagues} selected={filter} onSelect={select} />
        {/* The news of one user never stay on the page for the next. */}
        <main key={visit}>
          <ClubsContext value={clubs}>
            {view.page === 'article' ? (
              <ArticlePage
                key={view.id}
                api={api}
                id={view.id}
                backHref={filterToHref(filter)}
                onBack={() => go(filterToHref(filter), null)}
              />
            ) : (
              <OpenArticleContext value={openArticle}>
                <h1>{title}</h1>
                {known ? (
                  <Feed
                    key={filterToHref(known)}
                    api={api}
                    clock={clock}
                    filter={known}
                    memory={memory}
                  />
                ) : (
                  <p role="status" className="message">
                    A carregar notícias…
                  </p>
                )}
              </OpenArticleContext>
            )}
          </ClubsContext>
        </main>
      </div>
    </>
  );
}
