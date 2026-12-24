import { NewsApiError } from './types';

const TIMEOUT_MS = 10_000;

export interface User {
  /** Written by the user or by Google. Show it only as text. */
  name: string;
}

export interface SessionApi {
  /** Null when nobody is signed in. */
  getMe(signal: AbortSignal): Promise<User | null>;
  /** Gives the address that ends the sign-in at Keycloak too. Null when nobody was signed in. */
  signOut(): Promise<string | null>;
}

function field(value: unknown, name: string): string {
  const found =
    typeof value === 'object' && value !== null ? (value as Record<string, unknown>)[name] : null;
  if (typeof found !== 'string' || found.trim() === '') {
    throw new NewsApiError(`Unexpected answer from the API: ${name}`);
  }
  return found;
}

/** Plain `http` is only for a Keycloak on the computer of a developer. */
function safeRedirect(value: string): string {
  // `URL.parse` is shorter, but Safari 17.5, the oldest one that works, does not have it.
  const url = URL.canParse(value) ? new URL(value) : null;
  const safe =
    url?.protocol === 'https:' || (url?.protocol === 'http:' && url.hostname === 'localhost');
  if (!url || !safe) throw new NewsApiError('Unexpected answer from the API: redirectTo');
  return url.href;
}

function csrfToken(cookies: string): string | null {
  return /(?:^|;\s*)XSRF-TOKEN=([^;]+)/.exec(cookies)?.[1] ?? null;
}

/**
 * The account part of the PWA backend. The sign-in cookie is `HttpOnly`, so this code never sees it.
 * `readCookies` gives the text of `document.cookie`.
 */
export function createHttpSessionApi(fetcher: typeof fetch, readCookies: () => string): SessionApi {
  /** The JSON of the answer, or null after a 401. */
  async function request(address: string, init: RequestInit): Promise<unknown> {
    const timeout = AbortSignal.timeout(TIMEOUT_MS);
    const signal = init.signal ? AbortSignal.any([init.signal, timeout]) : timeout;
    let response: Response;
    try {
      response = await fetcher(address, { ...init, signal });
    } catch (cause) {
      throw new NewsApiError('The API did not answer', { cause });
    }
    if (response.status === 401) return null;
    if (!response.ok) throw new NewsApiError(`The API answered ${response.status}`);
    let body: unknown;
    try {
      body = await response.json();
    } catch (cause) {
      throw new NewsApiError('The answer of the API is not JSON', { cause });
    }
    // Only a 401 means that nobody is signed in.
    if (body === null) throw new NewsApiError('The answer of the API is empty');
    return body;
  }

  async function getMe(signal?: AbortSignal): Promise<User | null> {
    const body = await request('/api/v1/me', { signal });
    return body === null ? null : { name: field(body, 'name') };
  }

  return {
    getMe,
    async signOut() {
      let token = csrfToken(readCookies());
      if (token === null) {
        // The cookie is gone, for example after a sign-out in another tab. `/me` sets it again.
        if ((await getMe()) === null) return null;
        token = csrfToken(readCookies());
        if (token === null) throw new NewsApiError('The API gave no CSRF token');
      }
      const body = await request('/api/v1/sign-out', {
        method: 'POST',
        headers: { 'X-XSRF-TOKEN': token },
      });
      return body === null ? null : safeRedirect(field(body, 'redirectTo'));
    },
  };
}
