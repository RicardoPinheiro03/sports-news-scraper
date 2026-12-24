package pt.sportsnews.backend.news;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Which articles to list. Null or an empty list means "no limit".
 *
 * @param clubGroups an article must have at least one club of every group
 * @param words an article must have all of these in its title. Case and accents make no difference
 * @param from the first time that is included
 * @param to the first time that is not included
 */
public record ArticleFilter(
    List<Set<String>> clubGroups, String newspaper, List<String> words, Instant from, Instant to) {

  public static final ArticleFilter ALL = new ArticleFilter(List.of(), null, List.of(), null, null);

  public ArticleFilter {
    clubGroups = clubGroups.stream().map(Set::copyOf).toList();
    words = List.copyOf(words);
  }
}
