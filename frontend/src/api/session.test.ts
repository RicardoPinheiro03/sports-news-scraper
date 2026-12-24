import { afterEach, describe, expect, it, vi } from 'vitest';
import { createHttpSessionApi } from './session';
import { NewsApiError } from './types';

const LOGOUT = 'https://id.example/logout?client_id=pwa';

function setup(answers: (() => Response)[], cookies = 'theme=a; XSRF-TOKEN=abc-1; other=b') {
  const left = [...answers];
  const jar = { cookies };
  const fetcher = vi.fn<typeof fetch>(async () => {
    const next = left.shift();
    if (!next) throw new Error('Unexpected request');
    return next();
  });
  return { fetcher, jar, api: createHttpSessionApi(fetcher, () => jar.cookies) };
}

const json = (body: unknown) => () => Response.json(body);
const status = (code: number) => () => new Response(null, { status: code });
const idle = () => new AbortController().signal;

const paths = (fetcher: ReturnType<typeof setup>['fetcher']) =>
  fetcher.mock.calls.map(([to]) => to);

afterEach(() => vi.restoreAllMocks());

describe('getMe', () => {
  it('gives the name', async () => {
    const { api, fetcher } = setup([json({ name: 'Ana', later: 1 })]);
    await expect(api.getMe(idle())).resolves.toEqual({ name: 'Ana' });
    expect(paths(fetcher)).toEqual(['/api/v1/me']);
    expect(fetcher.mock.calls[0]?.[1]?.method).toBeUndefined();
  });

  it('gives null after a 401', async () => {
    await expect(setup([status(401)]).api.getMe(idle())).resolves.toBeNull();
  });

  it.each<[string, () => Response]>([
    ['a server error', status(503)],
    ['a page', () => new Response('<!doctype html>')],
    ['null', json(null)],
    ['a list', json(['Ana'])],
    ['no name', json({})],
    ['an empty name', json({ name: ' ' })],
    ['a name that is not text', json({ name: 7 })],
  ])('refuses %s', async (_, answer) => {
    await expect(setup([answer]).api.getMe(idle())).rejects.toThrow(NewsApiError);
  });

  it('reports a lost connection', async () => {
    const api = createHttpSessionApi(
      async () => Promise.reject(new TypeError('offline')),
      () => '',
    );
    await expect(api.getMe(idle())).rejects.toThrow(NewsApiError);
  });

  it('stops the request when the caller stops', async () => {
    const { api, fetcher } = setup([json({ name: 'Ana' })]);
    const controller = new AbortController();
    await api.getMe(controller.signal);
    const signal = fetcher.mock.calls[0]?.[1]?.signal;
    expect(signal?.aborted).toBe(false);
    controller.abort();
    expect(signal?.aborted).toBe(true);
  });
});

describe('signOut', () => {
  it('sends the CSRF token that the cookie has at that moment', async () => {
    const { api, fetcher, jar } = setup([json({ redirectTo: LOGOUT })]);
    jar.cookies = 'NOT-XSRF-TOKEN=wrong; XSRF-TOKEN=new-2';
    await expect(api.signOut()).resolves.toBe(LOGOUT);
    expect(fetcher).toHaveBeenCalledExactlyOnceWith(
      '/api/v1/sign-out',
      expect.objectContaining({ method: 'POST', headers: { 'X-XSRF-TOKEN': 'new-2' } }),
    );
  });

  it('gives null when the session was already over', async () => {
    await expect(setup([status(401)]).api.signOut()).resolves.toBeNull();
  });

  it('gives null without the cookie when nobody is signed in', async () => {
    const { api, fetcher } = setup([status(401)], '');
    await expect(api.signOut()).resolves.toBeNull();
    expect(paths(fetcher)).toEqual(['/api/v1/me']);
  });

  it('gets the cookie again when it is gone', async () => {
    const { api, fetcher, jar } = setup(
      [
        () => {
          jar.cookies = 'XSRF-TOKEN=again';
          return Response.json({ name: 'Ana' });
        },
        json({ redirectTo: LOGOUT }),
      ],
      '',
    );
    await expect(api.signOut()).resolves.toBe(LOGOUT);
    expect(paths(fetcher)).toEqual(['/api/v1/me', '/api/v1/sign-out']);
    expect(fetcher.mock.calls[1]?.[1]?.headers).toEqual({ 'X-XSRF-TOKEN': 'again' });
  });

  it('fails when the cookie stays away', async () => {
    const { api, fetcher } = setup([json({ name: 'Ana' })], '');
    await expect(api.signOut()).rejects.toThrow(NewsApiError);
    expect(paths(fetcher)).toEqual(['/api/v1/me']);
  });

  it.each([403, 500])('reports the answer %i', async (code) => {
    await expect(setup([status(code)]).api.signOut()).rejects.toThrow(NewsApiError);
  });

  it('accepts http on localhost, for development', async () => {
    const redirectTo = 'http://localhost:8180/logout';
    await expect(setup([json({ redirectTo })]).api.signOut()).resolves.toBe(redirectTo);
  });

  it.each([
    'http://id.example/logout',
    'http://localhost.evil.example/',
    'http://localhost@evil.example/',
    'javascript:alert(1)',
    ' java\nscript:alert(1)',
    'data:text/html,x',
    '//evil.example/',
    '/logout',
    '',
    null,
    7,
  ])('refuses to open %j', async (redirectTo) => {
    await expect(setup([json({ redirectTo })]).api.signOut()).rejects.toThrow(NewsApiError);
  });
});

it.each(['getMe', 'signOut'] as const)('stops %s after 10 seconds', async (name) => {
  const timer = new AbortController();
  const timeout = vi.spyOn(AbortSignal, 'timeout').mockReturnValue(timer.signal);
  const fetcher: typeof fetch = (_, init) =>
    new Promise((_resolve, reject) => {
      init?.signal?.addEventListener('abort', () => reject(new Error('stopped')));
    });
  const answer = createHttpSessionApi(fetcher, () => 'XSRF-TOKEN=a')[name](idle());
  expect(timeout).toHaveBeenCalledExactlyOnceWith(10_000);
  timer.abort();
  await expect(answer).rejects.toThrow('The API did not answer');
});
