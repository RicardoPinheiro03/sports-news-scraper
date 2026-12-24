package pt.sportsnews.backend.news;

import java.util.List;

/**
 * One article with its text.
 *
 * @param content null when we have no text, for example for a premium article
 */
public record Article(ArticleSummary summary, List<ArticlePart> content) {

  public Article {
    content = content == null ? null : List.copyOf(content);
    if (summary.hasText() != (content != null)) {
      throw new IllegalArgumentException("hasText and content do not match");
    }
  }
}
