package pt.sportsnews.backend.store;

import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import pt.sportsnews.backend.news.Article;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.ArticlePage;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.NewsUnavailableException;
import pt.sportsnews.backend.news.Position;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the newest news from Redis. It never writes there. An empty result means "read PostgreSQL".
 *
 * <p>Its exceptions have no cause from Jackson, because that message can contain the title.
 */
final class RedisNews {

  private static final Logger LOG = LoggerFactory.getLogger(RedisNews.class);
  private static final String READY = "news:v1:ready";
  private static final String FEED = "news:v1:feed";
  private static final String ARTICLE = "news:v1:article:";
  private static final JsonMapper JSON = JsonMapper.shared();

  private final StringRedisTemplate redis;
  private final Links links;

  RedisNews(RedisConnectionFactory connections, Links links) {
    this.redis = new StringRedisTemplate(connections);
    this.links = links;
  }

  /**
   * @param complete false when articles may be missing, because the sorted set ends here or an
   *     article can't be read. Use this page then only if PostgreSQL does not answer
   */
  record Page(ArticlePage page, boolean complete) {}

  Optional<Page> list(ArticleFilter filter, Position after, int limit) {
    Optional<String> feed = feed(filter);
    if (feed.isEmpty()) {
      return Optional.empty();
    }
    String filledAt = redis.opsForValue().get(READY);
    if (filledAt == null) {
      return Optional.empty();
    }
    // One more than the page. Without it, the set ends here, but older news can exist.
    Optional<List<Position>> found =
        after == null
            ? Optional.of(range(feed.get(), 0, limit))
            : rangeAfter(feed.get(), after, limit);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    List<Position> positions = found.get().stream().limit(limit).toList();

    List<String> keys = new ArrayList<>(List.of(READY));
    positions.forEach(position -> keys.add(ARTICLE + position.id()));
    List<String> values = redis.opsForValue().multiGet(keys);
    if (!filledAt.equals(values.getFirst())) {
      // Redis was filled again between the reads, so the set was perhaps not complete.
      return Optional.empty();
    }

    boolean complete = found.get().size() > limit;
    List<ArticleSummary> articles = new ArrayList<>();
    for (int i = 0; i < positions.size(); i++) {
      Position position = positions.get(i);
      String json = values.get(i + 1);
      if (json == null) {
        complete = false;
        continue;
      }
      try {
        JsonNode article = parse(position.id(), json);
        if (!sortTime(position.id(), article).equals(position.time())) {
          // The article changed between the reads.
          complete = false;
          continue;
        }
        summary(position.id(), article).ifPresent(articles::add);
      } catch (NewsUnavailableException e) {
        LOG.warn(e.getMessage());
        complete = false;
      }
    }
    Position next = positions.isEmpty() ? null : positions.getLast();
    return Optional.of(new Page(new ArticlePage(articles, next), complete));
  }

  Optional<Article> find(long id) {
    return article(id)
        .flatMap(json ->
            summary(id, json)
                .map(summary ->
                    new Article(
                        summary, summary.hasText() ? CleanText.parts(json.get("blocks")) : null)));
  }

  Optional<ArticleSummary> summary(long id) {
    return article(id).flatMap(json -> summary(id, json));
  }

  private static Optional<String> feed(ArticleFilter filter) {
    boolean onlyClubs =
        filter.newspaper() == null
            && filter.words().isEmpty()
            && filter.from() == null
            && filter.to() == null;
    if (onlyClubs && filter.clubGroups().isEmpty()) {
      return Optional.of(FEED);
    }
    if (onlyClubs
        && filter.clubGroups().size() == 1
        && filter.clubGroups().getFirst().size() == 1) {
      return Optional.of(FEED + ":club:" + filter.clubGroups().getFirst().iterator().next());
    }
    return Optional.empty();
  }

  /**
   * The positions after this one, or empty when it is not in the set. The range starts at the
   * position itself, which shows that no new article moved the ranks between the two reads.
   */
  private Optional<List<Position>> rangeAfter(String feed, Position after, int limit) {
    Long rank = redis.opsForZSet().reverseRank(feed, "%019d".formatted(after.id()));
    if (rank == null) {
      return Optional.empty();
    }
    List<Position> positions = range(feed, rank, rank + limit + 1);
    if (positions.isEmpty() || !positions.getFirst().equals(after)) {
      return Optional.empty();
    }
    return Optional.of(positions.subList(1, positions.size()));
  }

  private List<Position> range(String feed, long first, long last) {
    return redis.opsForZSet().reverseRangeWithScores(feed, first, last).stream()
        .map(RedisNews::position)
        .toList();
  }

  private static Position position(TypedTuple<String> tuple) {
    try {
      return new Position(
          Instant.ofEpochMilli(tuple.getScore().longValue()), Long.parseLong(tuple.getValue()));
    } catch (NumberFormatException e) {
      throw new NewsUnavailableException("A sorted set in Redis has a member that is no id", null);
    }
  }

  private Optional<JsonNode> article(long id) {
    List<String> values = redis.opsForValue().multiGet(List.of(READY, ARTICLE + id));
    if (values.contains(null)) {
      return Optional.empty();
    }
    return Optional.of(parse(id, values.getLast()));
  }

  private static JsonNode parse(long id, String json) {
    try {
      return JSON.readTree(json);
    } catch (JacksonException e) {
      throw unreadable(id);
    }
  }

  private static Instant sortTime(long id, JsonNode article) {
    try {
      return Instant.parse(text(article, "sort_at"));
    } catch (JacksonException | DateTimeException e) {
      throw unreadable(id);
    }
  }

  /** Empty when the link is not allowed. */
  private Optional<ArticleSummary> summary(long id, JsonNode json) {
    try {
      if (json.required("id").longValue() != id) {
        throw unreadable(id);
      }
      JsonNode isPremium = json.required("is_premium");
      JsonNode publishedAt = json.required("published_at");
      JsonNode clubs = json.required("clubs");
      if (!clubs.isArray()) {
        throw unreadable(id);
      }
      return links
          .check(id, text(json, "url"))
          .map(url ->
              new ArticleSummary(
                  id,
                  text(json, "newspaper"),
                  text(json, "title"),
                  url,
                  isPremium.isNull() ? null : isPremium.booleanValue(),
                  !json.required("blocks").isNull(),
                  publishedAt.isNull() ? null : Instant.parse(publishedAt.stringValue()),
                  Instant.parse(text(json, "first_seen_at")),
                  Instant.parse(text(json, "updated_at")),
                  sortTime(id, json),
                  clubs.values().stream().map(JsonNode::stringValue).toList()));
    } catch (JacksonException | DateTimeException e) {
      throw unreadable(id);
    }
  }

  private static String text(JsonNode article, String field) {
    return article.required(field).requireNonNull().stringValue();
  }

  private static NewsUnavailableException unreadable(long id) {
    return new NewsUnavailableException("Article " + id + " in Redis can't be read", null);
  }
}
