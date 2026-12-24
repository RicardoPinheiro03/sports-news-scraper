import { useEffect, useState } from 'react';
import type { Filter, NewsApi } from './api/types';
import { Feed } from './components/Feed';
import { LoginButton } from './components/LoginButton';
import { Menu } from './components/Menu';
import { filterFromSearch, filterName, filterToHref } from './filters';

interface Props {
  api: NewsApi;
  clock: () => Date;
  signInUrl: string | null;
  /** True when the news is made up. */
  demo: boolean;
}

const APP_NAME = 'Notícias da Bola';

export function App({ api, clock, signInUrl, demo }: Props) {
  const [filter, setFilter] = useState(() => filterFromSearch(window.location.search));
  const [loginNotice, setLoginNotice] = useState(false);
  const title = filterName(filter);

  useEffect(() => {
    const followAddress = () => setFilter(filterFromSearch(window.location.search));
    window.addEventListener('popstate', followAddress);
    return () => window.removeEventListener('popstate', followAddress);
  }, []);

  useEffect(() => {
    document.title = `${title} | ${APP_NAME}`;
  }, [title]);

  function select(next: Filter) {
    const href = filterToHref(next);
    if (href === filterToHref(filter)) return;
    window.history.pushState(null, '', href);
    setFilter(next);
    window.scrollTo(0, 0);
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
      {demo && <aside className="notice">Versão de demonstração: os títulos são inventados.</aside>}
      <div className="page">
        <Menu selected={filter} onSelect={select} />
        <main>
          <h1>{title}</h1>
          <Feed key={filterToHref(filter)} api={api} clock={clock} filter={filter} />
        </main>
      </div>
    </>
  );
}
