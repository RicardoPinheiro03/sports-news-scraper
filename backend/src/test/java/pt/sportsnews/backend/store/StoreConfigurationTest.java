package pt.sportsnews.backend.store;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pt.sportsnews.backend.store.TestArticle.article;

import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcClientAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.unit.DataSize;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.ArticlePart.ItemList;
import pt.sportsnews.backend.news.ArticlePart.Paragraph;
import pt.sportsnews.backend.news.LiveNews;
import pt.sportsnews.backend.news.NewsReader;
import pt.sportsnews.backend.news.NewsUnavailableException;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

/** Starts the beans with the settings of application.yaml. */
class StoreConfigurationTest {

  @Configuration(proxyBeanMethods = false)
  static class OtherBeans {
    @Bean
    Clock clock() {
      return Clock.systemUTC();
    }

    /** The sessions have their own connection. */
    @Bean
    @Qualifier("sessions")
    RedisConnectionFactory sessionRedisConnectionFactory() {
      return new LettuceConnectionFactory("localhost", 1);
    }
  }

  private final ApplicationContextRunner app =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withConfiguration(
              AutoConfigurations.of(
                  DataSourceAutoConfiguration.class,
                  JdbcTemplateAutoConfiguration.class,
                  JdbcClientAutoConfiguration.class,
                  DataRedisAutoConfiguration.class))
          .withUserConfiguration(OtherBeans.class, StoreConfiguration.class);

  private static String[] allDown() {
    int port = TestStores.closedPort();
    return new String[] {
      "DATABASE_URL=jdbc:postgresql://localhost:" + port + "/news",
      "REDIS_HOST=localhost",
      "REDIS_PORT=" + port,
      "STORAGE_ENDPOINT=http://localhost:" + port
    };
  }

  @BeforeEach
  void clear() {
    TestStores.clear();
  }

  @Test
  void startsWhenEverythingIsDown() {
    app.withPropertyValues(allDown())
        .run(context -> {
          assertThat(context).hasNotFailed();
          assertThat(context).hasSingleBean(NewsReader.class).hasSingleBean(LiveNews.class);
          assertThatThrownBy(
                  () -> context.getBean(NewsReader.class).list(ArticleFilter.ALL, null, 10))
              .isInstanceOf(NewsUnavailableException.class);
        });
  }

  @Test
  void readsArticlesFromTheRealStores() throws Exception {
    try (var garage = new Garage()) {
      var article = article(1, 1);
      TestStores.saveInDatabase(article);
      garage.save(
          TestArticle.TEXT_KEY,
          TestArticle.json(Map.of("version", 1, "blocks", TestArticle.BLOCKS)));

      app.withPropertyValues(
              "DATABASE_URL=" + TestStores.POSTGRES.getJdbcUrl(),
              "DATABASE_PASSWORD=" + TestStores.READER_PASSWORD,
              "REDIS_PORT=" + TestStores.redisPort(),
              "STORAGE_ENDPOINT=" + garage.endpoint(),
              "STORAGE_ACCESS_KEY=" + garage.reader.id(),
              "STORAGE_SECRET_KEY=" + garage.reader.secret())
          .run(context -> {
            assertThat(context).hasNotFailed();
            var found = context.getBean(NewsReader.class).find(1).orElseThrow();
            assertThat(found.summary()).isEqualTo(article.summary());
            assertThat(found.content())
                .containsExactly(
                    new Paragraph("Um parágrafo inventado."),
                    new ItemList(true, List.of("um", "dois")));

            assertThat(context.getBean(HikariDataSource.class).isReadOnly()).isTrue();
            assertThat(context.getBean(JdbcTemplate.class).getQueryTimeout()).isEqualTo(5);
          });
    }
  }

  @Test
  void doesNotStartWithWrongSettings() {
    for (String wrong :
        List.of("app.storage.bucket=", "app.storage.region=", "app.links.allowed-hosts=")) {
      app.withPropertyValues(allDown())
          .withPropertyValues(wrong)
          .run(context -> assertThat(context).hasFailed());
    }
  }

  @Test
  void refusesTlsForRedisInsteadOfIgnoringIt() {
    app.withPropertyValues(allDown())
        .withPropertyValues("spring.data.redis.ssl.enabled=true")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void theSecretKeyIsNotInTheText() {
    var properties =
        new StorageProperties(
            URI.create("http://localhost"),
            "garage",
            "articles",
            "a",
            "hidden",
            DataSize.ofBytes(1));

    assertThat(properties.toString()).doesNotContain("hidden");
  }

  /** The real article storage, with one user that can only read. */
  private static final class Garage implements AutoCloseable {

    private record Key(String id, String secret) {
      static Key random() {
        return new Key("GK" + hex(12), hex(32));
      }
    }

    final Key reader = Key.random();
    private final Key writer = Key.random();
    private final GenericContainer<?> container =
        new GenericContainer<>("dxflrs/garage:v2.1.0")
            .withExposedPorts(3900)
            .withCopyToContainer(
                Transferable.of(
                    """
                    metadata_dir = "/tmp/meta"
                    data_dir = "/tmp/data"
                    db_engine = "sqlite"
                    replication_factor = 1
                    rpc_bind_addr = "0.0.0.0:3901"
                    rpc_public_addr = "127.0.0.1:3901"
                    rpc_secret = "%s"
                    [s3_api]
                    s3_region = "garage"
                    api_bind_addr = "0.0.0.0:3900"
                    """
                        .formatted(hex(32))),
                "/etc/garage.toml")
            // The image has no shell, so Testcontainers can not look at the port from the inside.
            .waitingFor(Wait.forHttp("/").forPort(3900).forStatusCodeMatching(status -> true));

    Garage() throws Exception {
      container.start();
      String node = run("node", "id", "-q").trim();
      run("layout", "assign", "-z", "test", "-c", "100M", node.substring(0, node.indexOf('@')));
      run("layout", "apply", "--version", "1");
      run("bucket", "create", "articles");
      for (Key key : List.of(reader, writer)) {
        run("key", "import", "--yes", key.id(), key.secret());
      }
      run("bucket", "allow", "articles", "--read", "--key", reader.id());
      run("bucket", "allow", "articles", "--write", "--key", writer.id());
    }

    String endpoint() {
      return "http://localhost:" + container.getMappedPort(3900);
    }

    void save(String key, String json) {
      // Garage does not accept the checksums that the SDK adds to an upload by default.
      try (var s3 =
          S3Client.builder()
              .endpointOverride(URI.create(endpoint()))
              .region(Region.of("garage"))
              .credentialsProvider(
                  StaticCredentialsProvider.create(
                      AwsBasicCredentials.create(writer.id(), writer.secret())))
              .forcePathStyle(true)
              .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
              .build()) {
        s3.putObject(
            request -> request.bucket("articles").key(key),
            RequestBody.fromString(Contracts.checked(Contracts.CLEAN_TEXT, json), UTF_8));
      }
    }

    private String run(String... arguments) throws Exception {
      String[] command = new String[arguments.length + 1];
      command[0] = "/garage";
      System.arraycopy(arguments, 0, command, 1, arguments.length);
      ExecResult result = container.execInContainer(command);
      assertThat(result.getExitCode()).as(result.getStderr()).isZero();
      return result.getStdout();
    }

    private static String hex(int bytes) {
      byte[] random = new byte[bytes];
      new SecureRandom().nextBytes(random);
      return HexFormat.of().formatHex(random);
    }

    @Override
    public void close() {
      container.close();
    }
  }
}
