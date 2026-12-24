package pt.sportsnews.backend.news;

import java.util.List;
import java.util.Optional;

/** Reads the news. Each method throws {@link NewsUnavailableException} when it can't. */
public interface NewsReader {

  /**
   * List articles from new to old.
   *
   * @param after start after this position, or null for the first page
   */
  ArticlePage list(ArticleFilter filter, Position after, int limit);

  Optional<Article> find(long id);

  /** All clubs, in alphabetical order of their names. */
  List<Club> clubs();

  /** The state of each website that was checked at least once, in alphabetical order. */
  List<WebsiteStatus> websites();
}
