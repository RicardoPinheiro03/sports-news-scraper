package pt.sportsnews.backend.store;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Collator;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import pt.sportsnews.backend.news.Article;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.ArticlePage;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.Club;
import pt.sportsnews.backend.news.NewsUnavailableException;
import pt.sportsnews.backend.news.Position;
import pt.sportsnews.backend.news.WebsiteStatus;

/** Reads the news from PostgreSQL, and the article text from the storage. */
final class DatabaseNews {

  private static final String SELECT =
      """
      SELECT id, newspaper, title, url, is_premium, clean_text_key, published_at, first_seen_at,
             updated_at, sort_at, clubs
      FROM visible_articles a
      WHERE true
      """;

  /**
   * NFD splits "ã" into "a" and an accent, and the accent is then removed. This is before lower(),
   * which changes only ASCII letters in some databases.
   */
  private static final String PLAIN =
      "lower(regexp_replace(normalize(%s, NFD), '[\\u0300-\\u036f]', '', 'g'))";

  private final JdbcClient jdbc;
  private final TextStorage texts;
  private final Links links;

  DatabaseNews(JdbcClient jdbc, TextStorage texts, Links links) {
    this.jdbc = jdbc;
    this.texts = texts;
    this.links = links;
  }

  /**
   * @param summary empty when the link is not allowed
   * @param textKey null when the article has no text
   */
  private record Row(Position position, Optional<ArticleSummary> summary, String textKey) {}

  ArticlePage list(ArticleFilter filter, Position after, int limit) {
    List<Row> rows = read(() -> query(filter, after, limit + 1));
    boolean hasMore = rows.size() > limit;
    List<Row> page = hasMore ? rows.subList(0, limit) : rows;
    return new ArticlePage(
        page.stream().flatMap(row -> row.summary().stream()).toList(),
        hasMore ? page.getLast().position() : null);
  }

  Optional<Article> find(long id) {
    return row(id)
        .flatMap(row ->
            row.summary()
                .map(summary ->
                    new Article(summary, summary.hasText() ? texts.read(row.textKey()) : null)));
  }

  Optional<ArticleSummary> summary(long id) {
    return row(id).flatMap(Row::summary);
  }

  List<Club> clubs() {
    List<Club> clubs =
        read(() ->
            jdbc.sql("SELECT id, name FROM clubs")
                .query((rs, n) -> new Club(rs.getString("id"), rs.getString("name")))
                .list());
    // Not in SQL, because there the order depends on the settings of the database.
    Comparator<Object> portuguese = Collator.getInstance(Locale.of("pt", "PT"));
    return clubs.stream().sorted(Comparator.comparing(Club::name, portuguese)).toList();
  }

  List<WebsiteStatus> websites() {
    return read(() ->
        jdbc.sql(
                """
                SELECT website, last_check_at, last_success_at FROM website_status
                ORDER BY website COLLATE "C"
                """)
            .query((rs, n) -> {
              Instant checked = time(rs, "last_check_at");
              Instant success = time(rs, "last_success_at");
              return new WebsiteStatus(
                  rs.getString("website"), checked, success, checked.equals(success));
            })
            .list());
  }

  private Optional<Row> row(long id) {
    return read(
        () -> jdbc.sql(SELECT + "AND id = :id").param("id", id).query(this::toRow).optional());
  }

  private List<Row> query(ArticleFilter filter, Position after, int limit) {
    StringBuilder sql = new StringBuilder(SELECT);
    var params = new HashMap<String, Object>();
    if (after != null) {
      sql.append("AND (sort_at, id) < (:afterTime, :afterId)\n");
      params.put("afterTime", utc(after.time()));
      params.put("afterId", after.id());
    }
    int number = 0;
    for (Set<String> group : filter.clubGroups()) {
      String name = "clubs" + number++;
      sql.append("AND EXISTS (SELECT FROM article_clubs c WHERE c.article_id = a.id")
          .append(" AND c.club_id = ANY(:" + name + "))\n");
      params.put(name, group.toArray(String[]::new));
    }
    if (filter.newspaper() != null) {
      sql.append("AND newspaper = :newspaper\n");
      params.put("newspaper", filter.newspaper());
    }
    for (String word : filter.words()) {
      String name = "word" + number++;
      // Unlike LIKE, strpos has no special characters.
      sql.append(
          "AND strpos("
              + PLAIN.formatted("title")
              + ", "
              + PLAIN.formatted(":" + name)
              + ") > 0\n");
      params.put(name, word);
    }
    if (filter.from() != null) {
      sql.append("AND sort_at >= :from\n");
      params.put("from", utc(filter.from()));
    }
    if (filter.to() != null) {
      sql.append("AND sort_at < :to\n");
      params.put("to", utc(filter.to()));
    }
    sql.append("ORDER BY sort_at DESC, id DESC LIMIT :limit");
    params.put("limit", limit);
    return jdbc.sql(sql.toString()).params(params).query(this::toRow).list();
  }

  private Row toRow(ResultSet rs, int number) throws SQLException {
    long id = rs.getLong("id");
    String textKey = rs.getString("clean_text_key");
    Instant sortTime = time(rs, "sort_at");
    String newspaper = rs.getString("newspaper");
    String title = rs.getString("title");
    Boolean isPremium = rs.getObject("is_premium", Boolean.class);
    Instant publishedAt = time(rs, "published_at");
    Instant firstSeenAt = time(rs, "first_seen_at");
    Instant updatedAt = time(rs, "updated_at");
    List<String> clubs = List.of((String[]) rs.getArray("clubs").getArray());
    Optional<ArticleSummary> summary =
        links
            .check(id, rs.getString("url"))
            .map(url ->
                new ArticleSummary(
                    id,
                    newspaper,
                    title,
                    url,
                    isPremium,
                    textKey != null,
                    publishedAt,
                    firstSeenAt,
                    updatedAt,
                    sortTime,
                    clubs));
    return new Row(new Position(sortTime, id), summary, textKey);
  }

  private static Instant time(ResultSet rs, String column) throws SQLException {
    OffsetDateTime time = rs.getObject(column, OffsetDateTime.class);
    return time == null ? null : time.toInstant();
  }

  private static OffsetDateTime utc(Instant time) {
    return time.atOffset(ZoneOffset.UTC);
  }

  private static <T> T read(Supplier<T> query) {
    try {
      return query.get();
    } catch (DataAccessException e) {
      throw new NewsUnavailableException("The database can't be read", e);
    }
  }
}
