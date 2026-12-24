import { parseArticlePage } from './parse';
import { NewsApiError, SignInRequiredError, type NewsApi } from './types';

const TIMEOUT_MS = 10_000;

/** Reads the news from the PWA backend. The browser sends the sign-in cookie by itself. */
export function createHttpNewsApi(fetcher: typeof fetch): NewsApi {
  return {
    async listArticles(filter, cursor, signal) {
      const params = new URLSearchParams();
      if (filter.kind !== 'all') params.set(filter.kind, filter.id);
      if (cursor !== null) params.set('cursor', cursor);
      const query = params.toString();

      const response = await fetcher(`/api/v1/articles${query && `?${query}`}`, {
        headers: { Accept: 'application/json' },
        signal: AbortSignal.any([signal, AbortSignal.timeout(TIMEOUT_MS)]),
      });
      if (response.status === 401) throw new SignInRequiredError();
      if (!response.ok) throw new NewsApiError(`The API answered ${response.status}`);
      return parseArticlePage(await response.json());
    },
  };
}
