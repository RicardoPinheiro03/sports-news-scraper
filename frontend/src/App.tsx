import { useEffect, useState } from 'react';
import type { Filter, NewsApi } from './api/types';
import { APP_NAME } from './appName';
import { ArticlePage } from './components/ArticlePage';
import { Feed } from './components/Feed';
import { LoginButton } from './components/LoginButton';
import { Menu } from './components/Menu';
import { filterFromSearch, filterName, filterToHref, knownFilter } from './filters';
import { ClubsContext, useLists } from './lists';
import { articleHref, OpenArticleContext } from './navigation';

interface Props {
  api: NewsApi;
  clock: () => Date;
  signInUrl: string | null;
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

export function App({ api, clock, signInUrl, demo }: Props) {
  const [view, setView] = useState(viewFromAddress);
  const [loginNotice, setLoginNotice] = useState(false);
  const { leagues, clubs } = useLists(api);
  // Null while a league in the address waits for the list of leagues.
  const known = knownFilter(view.filter, leagues);
  const filter = known ?? view.filter;
  const title = known ? filterName(known, leagues) : 'Notícias';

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
          <LoginButton signInUrl={signInUrl} onUnavailable={() => setLoginNotice(true)} />
        </div>
        <div role="status">
          {loginNotice && (
            <p className="notice">Ainda não é possível entrar. As contas chegam com o servidor.</p>
          )}
        </div>
      </header>
      {demo && (
        <aside className="notice">Versão de demonstração: as notícias são inventadas.</aside>
      )}
      <div className="page">
        <Menu leagues={leagues} selected={filter} onSelect={select} />
        <main>
          <ClubsContext value={clubs}>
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
                {known ? (
                  <Feed key={filterToHref(known)} api={api} clock={clock} filter={known} />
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
