import { SignInRequiredError, type NewsApi } from './types';

/** What an answer says about the news: we can read it, it needs a sign-in, or we don't know. */
export type Access = 'readable' | 'sign-in' | 'unknown';

/** The same API, which also calls `onAnswer` after each request. */
export function watchSignIn(api: NewsApi, onAnswer: (access: Access) => void): NewsApi {
  async function watch<T>(request: Promise<T>, signal: AbortSignal): Promise<T> {
    // An answer that nobody waits for can be from before a new sign-in.
    const report = (access: Access) => {
      if (!signal.aborted) onAnswer(access);
    };
    try {
      const answer = await request;
      report('readable');
      return answer;
    } catch (error) {
      report(error instanceof SignInRequiredError ? 'sign-in' : 'unknown');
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
