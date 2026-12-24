import { useEffect, useRef, useState } from 'react';
import { SignInRequiredError, type Article, type Filter, type NewsApi } from '../api/types';
import { groupByDay } from '../dates';
import { ArticleRow } from './ArticleRow';

interface Props {
  api: NewsApi;
  clock: () => Date;
  filter: Filter;
}

type Status = 'loading' | 'ready' | 'failed' | 'sign-in';

interface Loaded {
  articles: Article[];
  nextCursor: string | null;
  at: Date;
}

/** The news of one filter. Give it a new `key` when the filter changes. */
export function Feed({ api, clock, filter }: Props) {
  const [status, setStatus] = useState<Status>('loading');
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  // Each new job starts one request, which continues after the given articles.
  const [job, setJob] = useState<{ after: Loaded | null; byButton: boolean }>({
    after: null,
    byButton: false,
  });
  const feed = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const controller = new AbortController();
    const { after } = job;
    api
      .listArticles(filter, after?.nextCursor ?? null, controller.signal)
      .then((page) => {
        if (controller.signal.aborted) return;
        const known = after?.articles ?? [];
        const ids = new Set(known.map(({ id }) => id));
        setLoaded({
          articles: [...known, ...page.articles.filter(({ id }) => !ids.has(id))],
          nextCursor: page.nextCursor,
          at: after?.at ?? clock(),
        });
        setStatus('ready');
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        setStatus(error instanceof SignInRequiredError ? 'sign-in' : 'failed');
      });
    return () => controller.abort();
  }, [api, clock, filter, job]);

  // The pressed button is gone while the news load, so the focus would be lost.
  useEffect(() => {
    const root = feed.current;
    if (!root || !job.byButton) return;
    // Leave the focus alone when the user moved it somewhere else in the meantime.
    const focused = document.activeElement;
    if (focused && focused !== document.body && !root.contains(focused)) return;

    if (status === 'failed') {
      root.querySelector<HTMLElement>(':scope > button')?.focus();
    } else if (status === 'ready' && loaded) {
      const old = new Set(job.after?.articles.map(({ id }) => id));
      // The same order as on the page.
      const shown = groupByDay(loaded.articles, loaded.at).flatMap((day) => day.articles);
      const first = shown.findIndex(({ id }) => !old.has(id));
      const links = root.querySelectorAll<HTMLElement>('h3 a');
      const next =
        root.querySelectorAll('article')[first]?.querySelector<HTMLElement>('h3 a') ??
        // A page can bring nothing new: stay at the end of the list.
        root.querySelector<HTMLElement>(':scope > button') ??
        links[links.length - 1];
      next?.focus();
    }
  }, [job, status, loaded]);

  function loadNext() {
    setStatus('loading');
    setJob({ after: loaded, byButton: true });
  }

  const days = loaded ? groupByDay(loaded.articles, loaded.at) : [];

  return (
    <div className="feed" ref={feed} aria-busy={status === 'loading'}>
      {days.map((day) => (
        <section key={day.key} aria-label={day.label}>
          <h2>{day.label}</h2>
          {day.articles.map((article) => (
            <ArticleRow key={article.id} article={article} />
          ))}
        </section>
      ))}

      <div role="status">
        {status === 'loading' && <p className="message">A carregar notícias…</p>}
        {status === 'ready' && days.length === 0 && (
          <p className="message">
            {loaded?.nextCursor == null
              ? 'Ainda não há notícias aqui. Escolhe outro clube ou competição.'
              : 'Ainda não encontrámos notícias. Carrega em Mostrar mais para continuar a procurar.'}
          </p>
        )}
        {status === 'sign-in' && (
          <p className="message">Para ver as notícias, carrega em Entrar no topo da página.</p>
        )}
        {status === 'failed' && (
          <p className="message">Não foi possível carregar as notícias. Tenta outra vez.</p>
        )}
      </div>

      {status === 'failed' && (
        <button type="button" className="button" onClick={loadNext}>
          Tentar de novo
        </button>
      )}
      {status === 'ready' && loaded?.nextCursor != null && (
        <button type="button" className="button" onClick={loadNext}>
          Mostrar mais
        </button>
      )}
    </div>
  );
}
