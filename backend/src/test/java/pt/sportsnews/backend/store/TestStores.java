package pt.sportsnews.backend.store;

import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.Delay;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Types;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.sql.DataSource;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * PostgreSQL and Redis for all test classes, started once. The methods do what the middleware does.
 */
final class TestStores {

  static final String READER_PASSWORD = UUID.randomUUID().toString();

  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:17-alpine")
          .withCopyFileToContainer(
              MountableFile.forHostPath(Contracts.file("schema.sql")),
              "/docker-entrypoint-initdb.d/1.sql")
          .withCopyFileToContainer(
              MountableFile.forHostPath(Contracts.file("reader.sql")),
              "/docker-entrypoint-initdb.d/2.sql");

  static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:8-alpine").withExposedPorts(6379);

  private static final ClientResources RESOURCES =
      ClientResources.builder().reconnectDelay(Delay.constant(Duration.ofMillis(100))).build();

  static final JdbcClient OWNER;
  static final StringRedisTemplate MIDDLEWARE;

  static {
    POSTGRES.start();
    REDIS.start();
    OWNER =
        JdbcClient.create(
            new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    OWNER.sql("ALTER ROLE news_reader PASSWORD '" + READER_PASSWORD + "'").update();
    MIDDLEWARE = new StringRedisTemplate(redis(REDIS.getMappedPort(6379)));
  }

  private TestStores() {}

  /** The connection as in the app, but it tries again sooner. */
  static LettuceConnectionFactory redis(int port) {
    var details =
        new DataRedisConnectionDetails() {
          @Override
          public Standalone getStandalone() {
            return Standalone.of("localhost", port);
          }
        };
    var factory = new StoreConfiguration().newsRedisConnectionFactory(details, RESOURCES);
    factory.afterPropertiesSet();
    return factory;
  }

  static int redisPort() {
    return REDIS.getMappedPort(6379);
  }

  static DataSource readerDatabase() {
    return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "news_reader", READER_PASSWORD);
  }

  static DataSource brokenDatabase() {
    return new DriverManagerDataSource(
        "jdbc:postgresql://localhost:" + closedPort() + "/news", "news_reader", "");
  }

  /**
   * Below the ports that Linux gives to outgoing connections. Otherwise one of them can take the
   * port before a test uses it again.
   */
  static int closedPort() {
    while (true) {
      int port = ThreadLocalRandom.current().nextInt(20_000, 32_000);
      try (var socket = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
        return socket.getLocalPort();
      } catch (IOException e) {
        // In use, so try another one.
      }
    }
  }

  static void clear() {
    OWNER.sql("TRUNCATE articles, article_links, clubs, article_clubs, checks").update();
    MIDDLEWARE.execute(
        (RedisCallback<Void>)
            connection -> {
              connection.serverCommands().flushAll();
              return null;
            });
    for (String club : List.of("benfica", "porto", "sporting")) {
      OWNER
          .sql("INSERT INTO clubs VALUES (?, ?)")
          .params(club, club.substring(0, 1).toUpperCase(Locale.ROOT) + club.substring(1))
          .update();
    }
  }

  static void saveInDatabase(TestArticle... articles) {
    for (TestArticle article : articles) {
      OWNER
          .sql(
              """
              INSERT INTO articles (id, newspaper, title_raw, title, is_premium, status,
                clean_text_key, published_at, first_seen_at, updated_at)
              OVERRIDING SYSTEM VALUE
              VALUES (:id, :newspaper, 'x', :title, :premium, 'clean', :key, :published, :seen, :seen)
              """)
          .param("id", article.id())
          .param("newspaper", article.newspaper())
          .param("title", article.title())
          .param("premium", article.isPremium(), Types.BOOLEAN)
          .param("key", article.hasText() ? TestArticle.TEXT_KEY : null, Types.VARCHAR)
          .param(
              "published",
              article.publishedAt() == null ? null : article.publishedAt().atOffset(ZoneOffset.UTC),
              Types.TIMESTAMP_WITH_TIMEZONE)
          .param("seen", article.firstSeenAt().atOffset(ZoneOffset.UTC))
          .update();
      OWNER
          .sql("INSERT INTO article_links VALUES (?, 'abola', ?)")
          .params(article.url(), article.id())
          .update();
      for (String club : article.clubs()) {
        OWNER.sql("INSERT INTO article_clubs VALUES (?, ?)").params(article.id(), club).update();
      }
    }
  }

  /** Also marks Redis as ready. */
  static void saveInRedis(TestArticle... articles) {
    for (TestArticle article : articles) {
      saveInRedis(
          article.id(),
          Contracts.checked(Contracts.REDIS_ARTICLE, TestArticle.json(article.fields())));
      addToFeed("news:v1:feed", article);
      article.clubs().forEach(club -> addToFeed("news:v1:feed:club:" + club, article));
    }
    MIDDLEWARE.opsForValue().set("news:v1:ready", "2026-01-02T12:00:00Z");
  }

  static void saveInRedis(long id, String json) {
    MIDDLEWARE.opsForValue().set("news:v1:article:" + id, json);
  }

  private static void addToFeed(String feed, TestArticle article) {
    MIDDLEWARE
        .opsForZSet()
        .add(feed, "%019d".formatted(article.id()), article.sortTime().toEpochMilli());
  }
}
