package pt.sportsnews.backend.news;

import java.util.List;

/**
 * One page of the news.
 *
 * @param next where the next page starts (after this position), or null on the last page
 */
public record ArticlePage(List<ArticleSummary> articles, Position next) {

  public ArticlePage {
    articles = List.copyOf(articles);
  }
}
