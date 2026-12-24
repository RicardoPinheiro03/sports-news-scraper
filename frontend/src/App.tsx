import { useEffect, useState } from 'react';
import type { SessionApi } from './api/session';
import type { Filter, NewsApi } from './api/types';
import { APP_NAME } from './appName';
import { Account } from './components/Account';
import { ArticlePage } from './components/ArticlePage';
import { Feed } from './components/Feed';
import { Menu } from './components/Menu';
import { filterFromSearch, filterName, filterToHref } from './filters';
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

export function App({ api, clock, signInUrl, session, openPage, demo }: Props) {
  const [view, setView] = useState(viewFromAddress);
  const [notice, setNotice] = useState(signInFailed);
  const { filter } = view;
  const title = filterName(filter);

  useEffect(() => {
    // A reload must not show the old message again.
    if (signInFailed() === null) return;
    const address = new URL(window.location.href);
    address.searchParams.delete('signin');
    window.history.replaceState(window.history.state, '', address);
  }, []);

  useEffect(() => {
    const followAddress = () => setView(viewFromAddress());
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
    go(href, null);
  }

  function openArticle(id: number) {
    // `/?clube=porto` gives `?clube=porto`, and `/` gives an empty query.
    go(articleHref(id), { from: filterToHref(filter).slice(1) });
  }

  return (
    <>
      <header>
        <div className="bar">
          <p className="brand">{APP_NAME}</p>
          <Account
            signInUrl={signInUrl}
            session={session}
            openPage={openPage}
            onNotice={setNotice}
          />
        </div>
        <div role="status">{notice !== null && <p className="notice">{notice}</p>}</div>
      </header>
      {demo && (
        <aside className="notice">Versão de demonstração: as notícias são inventadas.</aside>
      )}
      <div className="page">
        <Menu selected={filter} onSelect={select} />
        <main>
          {view.page === 'article' ? (
            <ArticlePage
              key={view.id}
              api={api}
              id={view.id}
              backHref={filterToHref(filter)}
              onBack={() => select(filter)}
            />
          ) : (
            <OpenArticleContext value={openArticle}>
              <h1>{title}</h1>
              <Feed key={filterToHref(filter)} api={api} clock={clock} filter={filter} />
            </OpenArticleContext>
          )}
        </main>
      </div>
    </>
  );
}
