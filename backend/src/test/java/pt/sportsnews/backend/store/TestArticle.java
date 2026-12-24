package pt.sportsnews.backend.store;

import java.net.URI;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.Position;
import tools.jackson.databind.json.JsonMapper;

/** An invented article, as the middleware saves it. */
record TestArticle(
    long id,
    Instant publishedAt,
    Instant firstSeenAt,
    String newspaper,
    String title,
    String url,
    Boolean isPremium,
    boolean hasText,
    List<String> clubs) {

  static final Instant NOON = Instant.parse("2026-01-02T12:00:00Z");
  static final String TEXT_KEY = "abola/clean/" + "a1".repeat(32);
  static final List<Map<String, Object>> BLOCKS =
      List.of(
          Map.of("type", "paragraph", "text", "Um parágrafo inventado."),
          Map.of("type", "list", "ordered", true, "items", List.of("um", "dois")));

  /** An article that is this many minutes older than noon. */
  static TestArticle article(long id, int minutesAgo, String... clubs) {
    Instant time = NOON.minusSeconds(60L * minutesAgo);
    return new TestArticle(
        id,
        time,
        time.plusSeconds(30),
        "A Bola",
        "Título inventado " + id,
        "https://www.abola.pt/noticia/" + id,
        false,
        true,
        Arrays.stream(clubs).sorted().toList());
  }

  TestArticle withTitle(String value) {
    return new TestArticle(
        id, publishedAt, firstSeenAt, newspaper, value, url, isPremium, hasText, clubs);
  }

  TestArticle withUrl(String value) {
    return new TestArticle(
        id, publishedAt, firstSeenAt, newspaper, title, value, isPremium, hasText, clubs);
  }

  TestArticle withNewspaper(String value) {
    return new TestArticle(
        id, publishedAt, firstSeenAt, value, title, url, isPremium, hasText, clubs);
  }

  TestArticle withPublishedAt(Instant value) {
    return new TestArticle(
        id, value, firstSeenAt, newspaper, title, url, isPremium, hasText, clubs);
  }

  TestArticle premium(Boolean value) {
    return new TestArticle(
        id, publishedAt, firstSeenAt, newspaper, title, url, value, false, clubs);
  }

  Instant sortTime() {
    return publishedAt == null || firstSeenAt.isBefore(publishedAt) ? firstSeenAt : publishedAt;
  }

  Position position() {
    return new Position(sortTime(), id);
  }

  ArticleSummary summary() {
    return new ArticleSummary(
        id,
        newspaper,
        title,
        URI.create(url),
        isPremium,
        hasText,
        publishedAt,
        firstSeenAt,
        firstSeenAt,
        sortTime(),
        clubs);
  }

  /** The value in Redis. */
  Map<String, Object> fields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("id", id);
    fields.put("newspaper", newspaper);
    fields.put("title", title);
    fields.put("url", url);
    fields.put("website", "abola");
    fields.put("section", null);
    fields.put("is_premium", isPremium);
    fields.put("published_at", publishedAt == null ? null : publishedAt.toString());
    fields.put("first_seen_at", firstSeenAt.toString());
    fields.put("updated_at", firstSeenAt.toString());
    fields.put("sort_at", sortTime().toString());
    fields.put("clubs", clubs);
    fields.put("blocks", hasText ? BLOCKS : null);
    return fields;
  }

  static String json(Object value) {
    return JsonMapper.shared().writeValueAsString(value);
  }
}
