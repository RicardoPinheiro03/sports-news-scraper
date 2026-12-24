import { SignInRequiredError, type NewsApi } from './types';

/** The same API, which also calls `onSignInRequired` after each 401. */
export function watchSignIn(api: NewsApi, onSignInRequired: () => void): NewsApi {
  async function watch<T>(request: Promise<T>, signal: AbortSignal): Promise<T> {
    try {
      return await request;
    } catch (error) {
      // An answer that nobody waits for can be from before a new sign-in.
      if (error instanceof SignInRequiredError && !signal.aborted) onSignInRequired();
      throw error;
    }
  }

  return {
    listArticles: (filter, cursor, signal) =>
      watch(api.listArticles(filter, cursor, signal), signal),
    getArticle: (id, signal) => watch(api.getArticle(id, signal), signal),
    listLeagues: (signal) => watch(api.listLeagues(signal), signal),
    listClubs: (signal) => watch(api.listClubs(signal), signal),
  };
}

const refuse = async () => Promise.reject(new SignInRequiredError());

/** After a sign-out we know the answer, so nothing asks the backend. */
export const SIGNED_OUT_API: NewsApi = {
  listArticles: refuse,
  getArticle: refuse,
  listLeagues: refuse,
  listClubs: refuse,
};
