/** One article in the feed, as `GET /api/v1/articles` gives it. */
export interface Article {
  id: number;
  newspaper: string;
  title: string;
  url: string;
  /** Null when the newspaper does not show it. */
  isPremium: boolean | null;
  /** Null when the newspaper has no time. */
  publishedAt: Date | null;
  firstSeenAt: Date;
  /** Club ids, such as `benfica`. */
  clubs: string[];
}

export interface ArticlePage {
  articles: Article[];
  /** Send it back to get the next page. Null on the last page. */
  nextCursor: string | null;
}

export type Filter =
  { kind: 'all' } | { kind: 'club'; id: string } | { kind: 'league'; id: string };

export interface NewsApi {
  listArticles(filter: Filter, cursor: string | null, signal: AbortSignal): Promise<ArticlePage>;
}

/** The backend wants a sign-in first (401). */
export class SignInRequiredError extends Error {
  override name = 'SignInRequiredError';
}

/** The backend failed, or its answer does not have the expected format. */
export class NewsApiError extends Error {
  override name = 'NewsApiError';
}
