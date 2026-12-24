package pt.sportsnews.backend.news;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** News in memory for tests. It notes each question for a list, and does not filter. */
public class FakeNewsReader implements NewsReader {

  /** One question for a list. */
  public record Question(ArticleFilter filter, Position after, int limit) {}

  public final List<Question> questions = new ArrayList<>();
  public final List<Article> articles = new ArrayList<>();
  public final List<Club> clubs = new ArrayList<>();
  public final List<WebsiteStatus> websites = new ArrayList<>();
  public Position next;
  public int clubReads;

  /** When set, every method throws it. */
  public RuntimeException failure;

  /** When set, only {@link #clubs()} throws it. */
  public RuntimeException clubFailure;

  public void clear() {
    questions.clear();
    articles.clear();
    clubs.clear();
    websites.clear();
    next = null;
    clubReads = 0;
    failure = null;
    clubFailure = null;
  }

  @Override
  public ArticlePage list(ArticleFilter filter, Position after, int limit) {
    failIfSet(failure);
    questions.add(new Question(filter, after, limit));
    return new ArticlePage(articles.stream().map(Article::summary).toList(), next);
  }

  @Override
  public Optional<Article> find(long id) {
    failIfSet(failure);
    return articles.stream().filter(article -> article.summary().id() == id).findFirst();
  }

  @Override
  public List<Club> clubs() {
    clubReads++;
    failIfSet(failure);
    failIfSet(clubFailure);
    return List.copyOf(clubs);
  }

  @Override
  public List<WebsiteStatus> websites() {
    failIfSet(failure);
    return List.copyOf(websites);
  }

  private static void failIfSet(RuntimeException failure) {
    if (failure != null) {
      throw failure;
    }
  }
}
