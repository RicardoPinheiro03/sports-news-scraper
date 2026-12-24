import type { Article } from './api/types';

export interface LoadedNews {
  articles: Article[];
  nextCursor: string | null;
  at: Date;
}

/** Where the reader was when an article opened. */
export interface Place {
  articleId: number;
  scrollY: number;
}

interface Kept {
  /** The address of the feed, such as `/?clube=porto`. */
  feed: string;
  news: LoadedNews;
  place: Place | null;
}

/** The last feed, so that the way back from an article finds it as it was. */
export interface FeedMemory {
  /** Keeps the news of one feed, and forgets any other feed. */
  keepNews(feed: string, news: LoadedNews): void;
  keepPlace(feed: string, place: Place): void;
  recall(feed: string): Kept | null;
  /** Drops all kept news. */
  forgetNews(): void;
}

/** Lives only in this page: nothing goes to the storage of the browser. */
export function createFeedMemory(): FeedMemory {
  let kept: Kept | null = null;
  const recall = (feed: string) => (kept?.feed === feed ? kept : null);

  return {
    recall,
    keepNews(feed, news) {
      kept = { feed, news, place: recall(feed)?.place ?? null };
    },
    keepPlace(feed, place) {
      const same = recall(feed);
      if (same) kept = { ...same, place };
    },
    forgetNews() {
      kept = null;
    },
  };
}
