package pt.sportsnews.backend.news;

import java.net.URI;
import java.time.Instant;
import java.util.List;

/**
 * One article without its text.
 *
 * @param url the original article, on the newspaper's own site when we have that address
 * @param isPremium null when the website does not show it
 * @param hasText true when we have the clean text, so the article can be read in the app
 * @param publishedAt null when the website has no time
 * @param sortTime the time that orders the news. A wrong publish time in the future does not change
 *     it
 * @param clubs the ids of the clubs, in alphabetical order
 */
public record ArticleSummary(
    long id,
    String newspaper,
    String title,
    URI url,
    Boolean isPremium,
    boolean hasText,
    Instant publishedAt,
    Instant firstSeenAt,
    Instant updatedAt,
    Instant sortTime,
    List<String> clubs) {

  public ArticleSummary {
    clubs = List.copyOf(clubs);
  }

  public Position position() {
    return new Position(sortTime, id);
  }
}
