package pt.sportsnews.backend.store;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import pt.sportsnews.backend.news.Article;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.ArticlePage;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.Club;
import pt.sportsnews.backend.news.NewsReader;
import pt.sportsnews.backend.news.NewsUnavailableException;
import pt.sportsnews.backend.news.Position;
import pt.sportsnews.backend.news.WebsiteStatus;

/** Reads Redis first, and PostgreSQL when Redis can't answer. */
final class FallbackNewsReader implements NewsReader {

  /** After a failure, Redis is not asked for this time, so that not every request waits for it. */
  static final Duration REDIS_PAUSE = Duration.ofSeconds(5);

  private static final Logger LOG = LoggerFactory.getLogger(FallbackNewsReader.class);

  private final RedisNews redis;
  private final DatabaseNews database;
  private final Clock clock;
  private volatile Instant redisPausedUntil = Instant.MIN;

  FallbackNewsReader(RedisNews redis, DatabaseNews database, Clock clock) {
    this.redis = redis;
    this.database = database;
    this.clock = clock;
  }

  @Override
  public ArticlePage list(ArticleFilter filter, Position after, int limit) {
    Optional<RedisNews.Page> recent = fromRedis(() -> redis.list(filter, after, limit));
    if (recent.isPresent() && recent.get().complete()) {
      return recent.get().page();
    }
    try {
      return database.list(filter, after, limit);
    } catch (NewsUnavailableException e) {
      if (recent.isEmpty() || recent.get().page().articles().isEmpty()) {
        throw e;
      }
      LOG.warn("The database does not answer, so a list shows only the news in Redis");
      return recent.get().page();
    }
  }

  @Override
  public Optional<Article> find(long id) {
    return fromRedis(() -> redis.find(id)).or(() -> database.find(id));
  }

  Optional<ArticleSummary> summary(long id) {
    return fromRedis(() -> redis.summary(id)).or(() -> database.summary(id));
  }

  @Override
  public List<Club> clubs() {
    return database.clubs();
  }

  @Override
  public List<WebsiteStatus> websites() {
    return database.websites();
  }

  private <T> Optional<T> fromRedis(Supplier<Optional<T>> read) {
    if (clock.instant().isBefore(redisPausedUntil)) {
      return Optional.empty();
    }
    try {
      return read.get();
    } catch (DataAccessException e) {
      redisPausedUntil = clock.instant().plus(REDIS_PAUSE);
      LOG.warn("Redis does not answer, so PostgreSQL is used: {}", e.getClass().getSimpleName());
    } catch (NewsUnavailableException e) {
      LOG.warn("Redis has unreadable data, so PostgreSQL is used: {}", e.getMessage());
    }
    return Optional.empty();
  }
}
