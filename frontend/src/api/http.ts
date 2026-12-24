import { parseArticlePage, parseFullArticle, parseNamedList } from './parse';
import { ArticleNotFoundError, NewsApiError, SignInRequiredError, type NewsApi } from './types';

const TIMEOUT_MS = 10_000;

/** Reads the news from the PWA backend. The browser sends the sign-in cookie by itself. */
export function createHttpNewsApi(fetcher: typeof fetch): NewsApi {
  /** One GET. Every failure becomes one of the errors of `types.ts`. */
  async function get(
    address: string,
    signal: AbortSignal,
    notFound?: () => Error,
  ): Promise<unknown> {
    let response: Response;
    try {
      response = await fetcher(address, {
        headers: { Accept: 'application/json' },
        signal: AbortSignal.any([signal, AbortSignal.timeout(TIMEOUT_MS)]),
      });
    } catch (cause) {
      throw new NewsApiError('The API did not answer', { cause });
    }
    if (response.status === 401) throw new SignInRequiredError();
    if (response.status === 404 && notFound) throw notFound();
    if (!response.ok) throw new NewsApiError(`The API answered ${response.status}`);
    try {
      return await response.json();
    } catch (cause) {
      throw new NewsApiError('The answer of the API is not JSON', { cause });
    }
  }

  return {
    async listArticles(filter, cursor, signal) {
      const params = new URLSearchParams();
      if (filter.kind !== 'all') params.set(filter.kind, filter.id);
      if (cursor !== null) params.set('cursor', cursor);
      const query = params.toString();
      return parseArticlePage(await get(`/api/v1/articles${query && `?${query}`}`, signal));
    },
    async getArticle(id, signal) {
      const address = `/api/v1/articles/${id}`;
      return parseFullArticle(await get(address, signal, () => new ArticleNotFoundError()));
    },
    async listLeagues(signal) {
      return parseNamedList(await get('/api/v1/leagues', signal), 'leagues');
    },
    async listClubs(signal) {
      return parseNamedList(await get('/api/v1/clubs', signal), 'clubs');
    },
  };
}
