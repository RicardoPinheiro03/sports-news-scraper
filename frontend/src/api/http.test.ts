import { afterEach, describe, expect, it, vi } from 'vitest';
import { createHttpNewsApi } from './http';
import { ArticleNotFoundError, NewsApiError, SignInRequiredError, type Filter } from './types';

function setup(answer: () => Response) {
  const fetcher = vi.fn<typeof fetch>(async () => answer());
  const api = createHttpNewsApi(fetcher);
  const signal = new AbortController().signal;
  return {
    fetcher,
    list: (filter: Filter = { kind: 'all' }, cursor: string | null = null) =>
      api.listArticles(filter, cursor, signal),
  };
}

const emptyPage = () => Response.json({ articles: [], nextCursor: null });

describe('createHttpNewsApi', () => {
  it.each<[Filter, string | null, string]>([
    [{ kind: 'all' }, null, '/api/v1/articles'],
    [{ kind: 'club', id: 'porto' }, null, '/api/v1/articles?club=porto'],
    [
      { kind: 'league', id: 'liga-europa' },
      'a&b',
      '/api/v1/articles?league=liga-europa&cursor=a%26b',
    ],
  ])('asks for %o with the cursor %s', async (filter, cursor, address) => {
    const { fetcher, list } = setup(emptyPage);
    await list(filter, cursor);
    expect(fetcher).toHaveBeenCalledWith(address, expect.anything());
  });

  it('reports that a sign-in is needed', async () => {
    const { list } = setup(() => new Response(null, { status: 401 }));
    await expect(list()).rejects.toThrow(SignInRequiredError);
  });

  it('reports a server error', async () => {
    const { list } = setup(() => new Response(null, { status: 503 }));
    await expect(list()).rejects.toThrow(NewsApiError);
  });

  it('refuses an answer that is not JSON', async () => {
    const { list } = setup(() => new Response('<!doctype html>'));
    await expect(list()).rejects.toThrow(NewsApiError);
  });

  it('stops the request when the caller stops', async () => {
    const fetcher = vi.fn<typeof fetch>(async () => emptyPage());
    const controller = new AbortController();
    await createHttpNewsApi(fetcher).listArticles({ kind: 'all' }, null, controller.signal);
    const signal = fetcher.mock.calls[0]?.[1]?.signal;
    expect(signal?.aborted).toBe(false);
    controller.abort();
    expect(signal?.aborted).toBe(true);
  });
});

describe('getArticle', () => {
  const raw = {
    id: 7,
    newspaper: 'Record',
    title: 'Título',
    url: 'https://www.record.pt/x',
    isPremium: false,
    opensIn: 'app',
    publishedAt: null,
    firstSeenAt: '2026-07-15T10:35:00Z',
    clubs: [],
    content: [{ type: 'paragraph', text: 'Texto' }],
  };
  const get = (fetcher: typeof fetch) =>
    createHttpNewsApi(fetcher).getArticle(7, new AbortController().signal);

  it('asks for the article by its id', async () => {
    const fetcher = vi.fn<typeof fetch>(async () => Response.json(raw));
    await expect(get(fetcher)).resolves.toMatchObject({ id: 7, content: raw.content });
    expect(fetcher).toHaveBeenCalledWith('/api/v1/articles/7', expect.anything());
  });

  it.each([
    [401, SignInRequiredError],
    [404, ArticleNotFoundError],
    [500, NewsApiError],
    [403, NewsApiError],
  ])('turns the status %i into %o', async (status, error) => {
    await expect(get(async () => new Response(null, { status }))).rejects.toThrow(error);
  });

  it('reports an answer that is not JSON, a wrong format and a lost network', async () => {
    await expect(get(async () => new Response('<html>'))).rejects.toThrow(NewsApiError);
    await expect(get(async () => Response.json({}))).rejects.toThrow(NewsApiError);
    await expect(get(async () => Promise.reject(new TypeError('offline')))).rejects.toThrow(
      NewsApiError,
    );
  });
});

describe.each([
  ['listLeagues', '/api/v1/leagues', 'leagues'],
  ['listClubs', '/api/v1/clubs', 'clubs'],
] as const)('%s', (method, address, field) => {
  const get = (fetcher: typeof fetch) =>
    createHttpNewsApi(fetcher)[method](new AbortController().signal);

  it('reads the list', async () => {
    const list = [{ id: 'a', name: 'A' }];
    const fetcher = vi.fn<typeof fetch>(async () => Response.json({ [field]: list }));
    await expect(get(fetcher)).resolves.toEqual(list);
    expect(fetcher).toHaveBeenCalledWith(address, expect.anything());
  });

  it('reports a needed sign-in, a server error and a wrong format', async () => {
    const status = (code: number) => async () => new Response(null, { status: code });
    await expect(get(status(401))).rejects.toThrow(SignInRequiredError);
    await expect(get(status(503))).rejects.toThrow(NewsApiError);
    await expect(get(async () => Response.json([]))).rejects.toThrow(NewsApiError);
  });
});

describe('timeout', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  const signal = new AbortController().signal;
  // Answers only by failing, when the request is stopped.
  const silent: typeof fetch = (_input, init) =>
    new Promise((_resolve, reject) => {
      init?.signal?.addEventListener('abort', () => reject(new DOMException('', 'AbortError')));
    });

  it.each(['listArticles', 'getArticle', 'listLeagues', 'listClubs'] as const)(
    '%s gives up after 10 seconds without an answer',
    async (method) => {
      vi.useFakeTimers();
      // The real AbortSignal.timeout does not follow the fake clock.
      const timeout = vi.spyOn(AbortSignal, 'timeout').mockImplementation((ms) => {
        const controller = new AbortController();
        setTimeout(() => controller.abort(), ms);
        return controller.signal;
      });
      const api = createHttpNewsApi(silent);
      const failed = vi.fn();
      const request =
        method === 'getArticle'
          ? api.getArticle(1, signal)
          : method === 'listArticles'
            ? api.listArticles({ kind: 'all' }, null, signal)
            : api[method](signal);
      request.catch(failed);

      await vi.advanceTimersByTimeAsync(9_999);
      expect(failed).not.toHaveBeenCalled();
      await vi.advanceTimersByTimeAsync(1);
      expect(failed).toHaveBeenCalledWith(expect.any(NewsApiError));
      expect(timeout).toHaveBeenCalledWith(10_000);
    },
  );
});
