package pt.sportsnews.backend.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pt.sportsnews.backend.store.TestArticle.article;
import static pt.sportsnews.backend.store.TestStores.MIDDLEWARE;
import static pt.sportsnews.backend.store.TestStores.saveInDatabase;
import static pt.sportsnews.backend.store.TestStores.saveInRedis;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.LongStream;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import pt.sportsnews.backend.news.Article;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.ArticlePage;
import pt.sportsnews.backend.news.ArticlePart.ItemList;
import pt.sportsnews.backend.news.ArticlePart.Paragraph;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.NewsUnavailableException;
import pt.sportsnews.backend.news.Position;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Tests RedisNews too. To see who answers, the two stores often have different titles. */
class FallbackNewsReaderTest {

  private static final ArticleFilter PORTO =
      new ArticleFilter(List.of(Set.of("porto")), null, List.of(), null, null);

  private static LettuceConnectionFactory redis;

  private final Links links = new Links(List.of("abola.pt"));
  private Instant now = TestArticle.NOON;
  private final InstantSource source = () -> now;
  private FallbackNewsReader news;
  private FallbackNewsReader onlyRedis;

  @BeforeAll
  static void connect() {
    redis = TestStores.redis(TestStores.redisPort());
  }

  @AfterAll
  static void disconnect() {
    redis.destroy();
  }

  @BeforeEach
  void start() {
    TestStores.clear();
    news = reader(redis, TestStores.readerDatabase());
    onlyRedis = reader(redis, TestStores.brokenDatabase());
  }

  private FallbackNewsReader reader(RedisConnectionFactory connections, DataSource database) {
    // No test here reads a text from the storage with success.
    TextStorage storage = TestS3.reader(TestStores.closedPort(), 1000);
    return new FallbackNewsReader(
        new RedisNews(connections, links),
        new DatabaseNews(JdbcClient.create(database), storage, links),
        source.withZone(ZoneOffset.UTC));
  }

  private static TestArticle old(TestArticle article) {
    return article.withTitle("Da base de dados");
  }

  private static List<Long> ids(ArticlePage page) {
    return page.articles().stream().map(ArticleSummary::id).toList();
  }

  @Test
  void readsTheFirstAndTheNextPageFromRedisWithoutTheDatabase() {
    saveInRedis(article(9, 1), article(10, 1), article(11, 1), article(2, 2), article(3, 3));

    ArticlePage first = onlyRedis.list(ArticleFilter.ALL, null, 2);
    assertThat(first)
        .isEqualTo(
            new ArticlePage(
                List.of(article(11, 1).summary(), article(10, 1).summary()),
                article(10, 1).position()));
    ArticlePage second = onlyRedis.list(ArticleFilter.ALL, first.next(), 2);
    assertThat(ids(second)).containsExactly(9L, 2L);
    assertThat(second.next()).isEqualTo(article(2, 2).position());
  }

  @Test
  void readsOneClubFromRedis() {
    saveInRedis(article(1, 1, "porto"), article(2, 2, "benfica"), article(3, 3, "porto"));

    assertThat(ids(onlyRedis.list(PORTO, null, 1))).containsExactly(1L);
  }

  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5, 7, 20})
  void goesOnFromRedisToTheDatabaseWithoutAGapOrARepeat(int limit) {
    // Redis ends in the middle of articles with the same time.
    TestArticle[] all =
        LongStream.rangeClosed(1, 12)
            .mapToObj(id -> article(id, id > 9 ? 0 : id > 3 ? 1 : 2, "porto"))
            .toArray(TestArticle[]::new);
    saveInDatabase(all);
    saveInRedis(List.of(all).subList(5, 12).toArray(TestArticle[]::new));

    for (ArticleFilter filter : List.of(ArticleFilter.ALL, PORTO)) {
      List<Long> seen = new ArrayList<>();
      Position next = null;
      do {
        ArticlePage page = news.list(filter, next, limit);
        seen.addAll(ids(page));
        next = page.next();
      } while (next != null);

      assertThat(seen).containsExactly(12L, 11L, 10L, 9L, 8L, 7L, 6L, 5L, 4L, 3L, 2L, 1L);
    }
  }

  @Test
  void theEndOfTheSortedSetIsNotTheEndOfTheNews() {
    saveInDatabase(article(1, 1), article(2, 2), article(3, 3));
    saveInRedis(article(1, 1), article(2, 2));

    assertThat(news.list(ArticleFilter.ALL, null, 2).next()).isEqualTo(article(2, 2).position());
  }

  @Test
  void showsWhatRedisHasWhenTheDatabaseIsDown() {
    saveInRedis(article(1, 1), article(2, 2), article(3, 3));

    ArticlePage page = onlyRedis.list(ArticleFilter.ALL, null, 10);

    assertThat(ids(page)).containsExactly(1L, 2L, 3L);
    // Not null, because there can be older news.
    assertThat(page.next()).isEqualTo(article(3, 3).position());
    assertThatThrownBy(() -> onlyRedis.list(ArticleFilter.ALL, page.next(), 10))
        .isInstanceOf(NewsUnavailableException.class);
  }

  @Test
  void usesTheDatabaseForAPositionThatIsNotInRedis() {
    saveInDatabase(old(article(1, 1)), old(article(3, 3)), old(article(4, 4)));
    saveInRedis(article(1, 1), article(3, 3), article(4, 4));

    // Article 2 was removed. Article 1 had another time when the page was made.
    for (Position after :
        List.of(article(2, 2).position(), new Position(article(2, 2).sortTime(), 1))) {
      ArticlePage page = news.list(ArticleFilter.ALL, after, 1);
      assertThat(page.articles()).containsExactly(old(article(3, 3)).summary());
    }
  }

  @Test
  void usesTheDatabaseForOtherFilters() {
    saveInDatabase(old(article(1, 1, "porto", "benfica")));
    saveInRedis(article(1, 1, "porto", "benfica"), article(2, 2, "porto", "benfica"));

    var porto = Set.of("porto");
    for (ArticleFilter filter :
        List.of(
            new ArticleFilter(List.of(porto, Set.of("benfica")), null, List.of(), null, null),
            new ArticleFilter(List.of(Set.of("porto", "benfica")), null, List.of(), null, null),
            new ArticleFilter(List.of(porto), "A Bola", List.of(), null, null),
            new ArticleFilter(List.of(porto), null, List.of("dados"), null, null),
            new ArticleFilter(List.of(porto), null, List.of(), Instant.EPOCH, null),
            new ArticleFilter(List.of(porto), null, List.of(), null, TestArticle.NOON))) {
      assertThat(news.list(filter, null, 1).articles())
          .containsExactly(old(article(1, 1, "porto", "benfica")).summary());
    }
  }

  @Test
  void usesTheDatabaseWhenRedisIsNotReady() {
    saveInDatabase(old(article(1, 1)).premium(false));
    saveInRedis(article(1, 1), article(2, 2));
    MIDDLEWARE.delete("news:v1:ready");

    assertThat(ids(news.list(ArticleFilter.ALL, null, 1))).containsExactly(1L);
    assertThat(news.list(ArticleFilter.ALL, null, 1).next()).isNull();
    assertThat(news.find(1).orElseThrow().summary().title()).isEqualTo("Da base de dados");
  }

  @Test
  void usesTheDatabaseWhenAnArticleIsMissingInRedis() {
    saveInDatabase(old(article(1, 1)), old(article(2, 2)), old(article(3, 3)));
    saveInRedis(article(1, 1), article(2, 2), article(3, 3));
    MIDDLEWARE.delete("news:v1:article:2");

    ArticlePage page = news.list(ArticleFilter.ALL, null, 2);
    assertThat(page.articles())
        .containsExactly(old(article(1, 1)).summary(), old(article(2, 2)).summary());
    // Without the database, the other articles are better than nothing.
    assertThat(ids(onlyRedis.list(ArticleFilter.ALL, null, 2))).containsExactly(1L);
  }

  @Test
  void usesTheDatabaseWhenAnArticleHasAnotherTimeThanTheSortedSet() {
    saveInDatabase(old(article(1, 1)), old(article(2, 2)));
    saveInRedis(article(1, 1), article(2, 2));
    saveInRedis(1, TestArticle.json(article(1, 5).fields()));

    assertThat(news.list(ArticleFilter.ALL, null, 1).articles())
        .containsExactly(old(article(1, 1)).summary());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "not json",
        "[]",
        "{}",
        "{\"id\":2}",
        "{\"title\":null}",
        "{\"title\":7}",
        "{\"url\":null}",
        "{\"sort_at\":\"yesterday\"}",
        "{\"first_seen_at\":null}",
        "{\"is_premium\":\"no\"}",
        "{\"clubs\":null}",
        "{\"clubs\":[1]}"
      })
  void usesTheDatabaseWhenRedisHasUnreadableData(String change) {
    saveInDatabase(old(article(1, 1)).premium(false), old(article(2, 2)));
    saveInRedis(article(1, 1), article(2, 2));
    String json = change;
    if (change.startsWith("{\"")) {
      Map<String, Object> fields = article(1, 1).fields();
      fields.putAll(
          JsonMapper.shared().readValue(change, new TypeReference<Map<String, Object>>() {}));
      json = TestArticle.json(fields);
    }
    saveInRedis(1, json);

    assertThat(news.list(ArticleFilter.ALL, null, 1).articles())
        .containsExactly(old(article(1, 1)).premium(false).summary());
    assertThat(news.find(1).orElseThrow().summary().title()).isEqualTo("Da base de dados");
  }

  @Test
  void usesTheDatabaseWhenTheSortedSetHasAMemberThatIsNoId() {
    saveInDatabase(article(1, 1));
    saveInRedis(article(1, 1), article(2, 2));
    MIDDLEWARE.opsForZSet().add("news:v1:feed", "x", TestArticle.NOON.toEpochMilli());

    assertThat(ids(news.list(ArticleFilter.ALL, null, 1))).containsExactly(1L);
  }

  @Test
  void findsAnArticleInRedisWithoutTheDatabase() {
    var premium = article(2, 2).premium(true);
    saveInRedis(article(1, 1), premium);

    assertThat(onlyRedis.find(1))
        .contains(
            new Article(
                article(1, 1).summary(),
                List.of(
                    new Paragraph("Um parágrafo inventado."),
                    new ItemList(true, List.of("um", "dois")))));
    assertThat(onlyRedis.find(2)).contains(new Article(premium.summary(), null));
    assertThat(onlyRedis.summary(1)).contains(article(1, 1).summary());
  }

  @Test
  void findsAnOlderArticleInTheDatabase() {
    var older = article(1, 1).premium(true);
    saveInDatabase(older);
    saveInRedis(article(2, 0));

    assertThat(news.find(1)).contains(new Article(older.summary(), null));
    assertThat(news.summary(1)).contains(older.summary());
    assertThat(news.find(404)).isEmpty();
  }

  @Test
  void aTextInRedisThatCanNotBeReadIsNotHidden() {
    saveInRedis(article(1, 1));
    Map<String, Object> fields = article(1, 1).fields();
    fields.put("blocks", List.of(Map.of("type", "video", "text", "x")));
    saveInRedis(1, TestArticle.json(fields));

    assertThatThrownBy(() -> onlyRedis.find(1)).isInstanceOf(NewsUnavailableException.class);
  }

  @Test
  void leavesOutABadLinkButStillGoesOn() {
    var bad = article(2, 2).withUrl("https://example.com/x");
    saveInDatabase(article(1, 1), bad, article(3, 3));
    saveInRedis(article(1, 1), bad, article(3, 3));

    ArticlePage page = onlyRedis.list(ArticleFilter.ALL, null, 2);
    assertThat(ids(page)).containsExactly(1L);
    assertThat(page.next()).isEqualTo(bad.position());
    assertThat(news.find(2)).isEmpty();
  }

  @Test
  void usesTheDatabaseWhenRedisIsDown() {
    saveInDatabase(article(1, 1).premium(true));
    var broken = TestStores.redis(TestStores.closedPort());
    try {
      var reader = reader(broken, TestStores.readerDatabase());
      assertThat(ids(reader.list(ArticleFilter.ALL, null, 10))).containsExactly(1L);
      assertThat(reader.find(1)).isPresent();
    } finally {
      broken.destroy();
    }
  }

  @Test
  void onlyTheFirstRequestWaitsForARedisThatDoesNotAnswer() throws Exception {
    saveInDatabase(article(1, 1));
    try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
      var slow = TestStores.redis(silent.getLocalPort());
      try {
        var reader = reader(slow, TestStores.readerDatabase());
        assertThat(timeToList(reader)).isBetween(Duration.ofMillis(900), Duration.ofSeconds(4));
        assertThat(timeToList(reader)).isLessThan(Duration.ofMillis(900));
        now = now.plus(FallbackNewsReader.REDIS_PAUSE);
        assertThat(timeToList(reader)).isGreaterThan(Duration.ofMillis(900));
      } finally {
        slow.destroy();
      }
    }
  }

  private static Duration timeToList(FallbackNewsReader reader) {
    long start = System.nanoTime();
    assertThat(ids(reader.list(ArticleFilter.ALL, null, 10))).containsExactly(1L);
    return Duration.ofNanos(System.nanoTime() - start);
  }

  @Test
  void usesRedisAgainWhenItIsBack() throws Exception {
    saveInRedis(article(1, 1), article(2, 2));
    try (var proxy = new TestProxy(TestStores.redisPort())) {
      proxy.start();
      var connections = TestStores.redis(proxy.port());
      try {
        var reader = reader(connections, TestStores.brokenDatabase());
        assertThat(ids(reader.list(ArticleFilter.ALL, null, 1))).containsExactly(1L);
        proxy.stop();
        assertThatThrownBy(() -> reader.list(ArticleFilter.ALL, null, 1))
            .isInstanceOf(NewsUnavailableException.class);
        proxy.start();
        Awaitility.await()
            .ignoreExceptions()
            .untilAsserted(() -> {
              now = now.plus(FallbackNewsReader.REDIS_PAUSE);
              assertThat(ids(reader.list(ArticleFilter.ALL, null, 1))).containsExactly(1L);
            });
      } finally {
        connections.destroy();
      }
    }
  }

  @Test
  void reportsThatBothAreDown() {
    var broken = TestStores.redis(TestStores.closedPort());
    try {
      var reader = reader(broken, TestStores.brokenDatabase());
      assertThatThrownBy(() -> reader.list(ArticleFilter.ALL, null, 10))
          .isInstanceOf(NewsUnavailableException.class);
      assertThatThrownBy(() -> reader.find(1)).isInstanceOf(NewsUnavailableException.class);
    } finally {
      broken.destroy();
    }
  }
}
