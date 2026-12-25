import { describe, expect, it, vi } from 'vitest';
import { article, fakeApi, LEAGUES } from '../test/articles';
import { SIGNED_OUT_API, watchSignIn } from './signIn';
import { NewsApiError, SignInRequiredError, type NewsApi } from './types';

const signal = new AbortController().signal;

const calls: [string, (api: NewsApi, signal: AbortSignal) => Promise<unknown>][] = [
  ['listArticles', (api, stop) => api.listArticles({ kind: 'all' }, 'next', stop)],
  ['getArticle', (api, stop) => api.getArticle(7, stop)],
  ['listLeagues', (api, stop) => api.listLeagues(stop)],
  ['listClubs', (api, stop) => api.listClubs(stop)],
];

function failing(error: Error): NewsApi {
  const fail = async () => Promise.reject(error);
  return { listArticles: fail, getArticle: fail, listLeagues: fail, listClubs: fail };
}

describe('watchSignIn', () => {
  it.each(calls)('reports a 401 of %s, and gives the same error', async (_name, call) => {
    const report = vi.fn();
    const error = new SignInRequiredError();
    await expect(call(watchSignIn(failing(error), report), signal)).rejects.toBe(error);
    expect(report).toHaveBeenCalledExactlyOnceWith('sign-in');
  });

  it.each(calls)('knows nothing after another error of %s', async (_name, call) => {
    const report = vi.fn();
    const error = new NewsApiError('broken');
    await expect(call(watchSignIn(failing(error), report), signal)).rejects.toBe(error);
    expect(report).toHaveBeenCalledExactlyOnceWith('unknown');
  });

  it.each(calls)('reports that %s is readable', async (_name, call) => {
    const report = vi.fn();
    await call(watchSignIn(fakeApi(), report), signal);
    expect(report).toHaveBeenCalledExactlyOnceWith('readable');
  });

  it('does not report the answer of a stopped request', async () => {
    const report = vi.fn();
    const api = watchSignIn(failing(new SignInRequiredError()), report);
    await expect(api.listClubs(AbortSignal.abort())).rejects.toThrow(SignInRequiredError);
    await watchSignIn(fakeApi(), report).listClubs(AbortSignal.abort());
    expect(report).not.toHaveBeenCalled();
  });

  it('passes the arguments and the answers on', async () => {
    const full = { ...article(), content: null };
    const inner = fakeApi({ getArticle: vi.fn<NewsApi['getArticle']>().mockResolvedValue(full) });
    const api = watchSignIn(inner, vi.fn());
    const filter = { kind: 'club', id: 'porto' } as const;
    expect(await api.listArticles(filter, 'next', signal)).toEqual({
      articles: [],
      nextCursor: null,
    });
    expect(inner.listArticles).toHaveBeenCalledExactlyOnceWith(filter, 'next', signal);
    expect(await api.getArticle(7, signal)).toBe(full);
    expect(inner.getArticle).toHaveBeenCalledExactlyOnceWith(7, signal);
    expect(await api.listLeagues(signal)).toBe(LEAGUES);
    expect(await api.listClubs(signal)).toEqual([{ id: 'braga', name: 'Braga' }]);
  });
});

describe('SIGNED_OUT_API', () => {
  it.each(calls)('refuses %s', async (_name, call) => {
    await expect(call(SIGNED_OUT_API, signal)).rejects.toThrow(SignInRequiredError);
  });
});
