import { describe, expect, it, vi } from 'vitest';
import { createHttpNewsApi } from './http';
import { NewsApiError, SignInRequiredError, type Filter } from './types';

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
    await expect(list()).rejects.toThrow();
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
