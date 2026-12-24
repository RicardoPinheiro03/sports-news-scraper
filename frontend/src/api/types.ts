/** One article in the feed, as `GET /api/v1/articles` gives it. */
export interface Article {
  id: number;
  newspaper: string;
  title: string;
  url: string;
  /** Null when the newspaper does not show it. */
  isPremium: boolean | null;
  /** Where the text can be read: in the app, or only on the website of the newspaper. */
  opensIn: 'app' | 'newspaper';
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

/** One part of the clean text of an article. It is never HTML. */
export type ContentPart =
  | { type: 'paragraph' | 'subheading' | 'quote'; text: string }
  | { type: 'list'; ordered: boolean; items: string[] };

/** One article with its text, as `GET /api/v1/articles/{id}` gives it. */
export interface FullArticle extends Article {
  /** Null when only the newspaper has the text. */
  content: ContentPart[] | null;
}

/** A club or a league. */
export interface Named {
  id: string;
  name: string;
}

export type Filter =
  { kind: 'all' } | { kind: 'club'; id: string } | { kind: 'league'; id: string };

export interface NewsApi {
  listArticles(filter: Filter, cursor: string | null, signal: AbortSignal): Promise<ArticlePage>;
  getArticle(id: number, signal: AbortSignal): Promise<FullArticle>;
  listLeagues(signal: AbortSignal): Promise<Named[]>;
  listClubs(signal: AbortSignal): Promise<Named[]>;
}

/** The backend wants a sign-in first (401). */
export class SignInRequiredError extends Error {
  override name = 'SignInRequiredError';
}

/** The backend does not have this article (404). */
export class ArticleNotFoundError extends Error {
  override name = 'ArticleNotFoundError';
}

/** The backend failed, or its answer does not have the expected format. */
export class NewsApiError extends Error {
  override name = 'NewsApiError';
}
