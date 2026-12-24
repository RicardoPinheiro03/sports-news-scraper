import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { SignInRequiredError, type Filter, type NewsApi } from '../api/types';
import { groupByDay } from '../dates';
import type { FeedMemory, LoadedNews } from '../feedMemory';
import { filterToHref } from '../filters';
import { articleHref } from '../navigation';
import { ArticleRow } from './ArticleRow';

interface Props {
  api: NewsApi;
  clock: () => Date;
  filter: Filter;
  memory: FeedMemory;
}

type Status = 'loading' | 'ready' | 'failed' | 'sign-in';

interface Job {
  after: LoadedNews | null;
  byButton: boolean;
}

/** The news of one filter. Give it a new `key` when the filter changes. */
export function Feed({ api, clock, filter, memory }: Props) {
  const address = filterToHref(filter);
  // Not null on the way back from an article.
  const [kept] = useState(() => memory.recall(address));
  const [status, setStatus] = useState<Status>(kept ? 'ready' : 'loading');
  const [loaded, setLoaded] = useState(kept?.news ?? null);
  // Each new job starts one request, which continues after the given articles.
  const [job, setJob] = useState<Job | null>(kept ? null : { after: null, byButton: false });
  const feed = useRef<HTMLDivElement>(null);

  useLayoutEffect(() => {
    if (!kept?.place) return;
    const { articleId, scrollY } = kept.place;
    window.scrollTo(0, scrollY);
    // Do not take the focus from a reader who is in the menu or the header.
    if (document.activeElement !== document.body) return;
    feed.current
      ?.querySelector<HTMLElement>(`h3 a[href="${articleHref(articleId)}"]`)
      ?.focus({ preventScroll: true });
  }, [kept]);

  useEffect(() => {
    if (job === null) return;
    const controller = new AbortController();
    const { after } = job;
    api
      .listArticles(filter, after?.nextCursor ?? null, controller.signal)
      .then((page) => {
        if (controller.signal.aborted) return;
        const known = after?.articles ?? [];
        const ids = new Set(known.map(({ id }) => id));
        const news = {
          articles: [...known, ...page.articles.filter(({ id }) => !ids.has(id))],
          nextCursor: page.nextCursor,
          at: after?.at ?? clock(),
        };
        memory.keepNews(address, news);
        setLoaded(news);
        setStatus('ready');
      })
      .catch((error: unknown) => {
        if (controller.signal.aborted) return;
        if (error instanceof SignInRequiredError) {
          memory.forgetNews();
          setStatus('sign-in');
        } else setStatus('failed');
      });
    return () => controller.abort();
  }, [api, clock, filter, address, memory, job]);

  // The pressed button is gone while the news load, so the focus would be lost.
  useEffect(() => {
    const root = feed.current;
    if (!root || !job?.byButton) return;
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
