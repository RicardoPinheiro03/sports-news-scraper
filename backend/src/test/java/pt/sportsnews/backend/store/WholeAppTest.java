package pt.sportsnews.backend.store;

import static org.assertj.core.api.Assertions.assertThat;
import static pt.sportsnews.backend.security.Browser.location;
import static pt.sportsnews.backend.store.TestArticle.article;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import pt.sportsnews.backend.BackendApplication;
import pt.sportsnews.backend.security.Browser;
import pt.sportsnews.backend.security.FakeKeycloak;
import pt.sportsnews.backend.web.Contract;
import tools.jackson.databind.JsonNode;

/** All parts together, as in production, with real databases and made-up news. */
// The app listens to the Redis that the other tests share, so it must stop after these tests.
@DirtiesContext
@Timeout(60)
@SpringBootTest(
    classes = BackendApplication.class,
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.server.port=0",
      "app.url=https://news.invalid",
      "app.keycloak.client-secret=made-up-secret",
      "app.session-redis.password=made-up",
      "app.storage.access-key=made-up",
      "app.storage.secret-key=made-up"
    })
class WholeAppTest {

  private static final String ARTICLES = "/api/v1/articles";
  private static final String ARTICLE = "/api/v1/articles/{id}";
  private static final FakeKeycloak KEYCLOAK = new FakeKeycloak();
  private static final TestS3 STORAGE = storage();
  private static final GenericContainer<?> SESSIONS =
      new GenericContainer<>("redis:8-alpine")
          .withCommand("redis-server", "--requirepass", "made-up")
          .withExposedPorts(6379);

  private static TestS3 storage() {
    try {
      return new TestS3();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @DynamicPropertySource
  static void settings(DynamicPropertyRegistry registry) {
    SESSIONS.start();
    registry.add("app.keycloak.issuer", () -> FakeKeycloak.ISSUER);
    registry.add("app.keycloak.internal-url", KEYCLOAK::internalUrl);
    registry.add("app.session-redis.host", SESSIONS::getHost);
    registry.add("app.session-redis.port", SESSIONS::getFirstMappedPort);
    registry.add("app.storage.endpoint", () -> "http://localhost:" + STORAGE.port());
    registry.add("spring.datasource.url", TestStores.POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.password", () -> TestStores.READER_PASSWORD);
    registry.add("spring.data.redis.port", TestStores::redisPort);
  }

  @AfterAll
  static void stop() {
    KEYCLOAK.close();
    STORAGE.close();
    SESSIONS.stop();
  }

  @LocalServerPort int port;
  private final Browser browser = new Browser();

  @BeforeEach
  void news() {
    TestStores.clear();
    STORAGE.objects.put(
        "/articles/" + TestArticle.TEXT_KEY,
        TestArticle.json(Map.of("version", 1, "blocks", TestArticle.BLOCKS))
            .getBytes(StandardCharsets.UTF_8));
  }

  private String url(String path) {
    return "http://localhost:" + port + path;
  }

  private void signIn() {
    HttpResponse<String> answer = KEYCLOAK.signIn(browser, url(""));
    assertThat(answer.statusCode()).isEqualTo(302);
    assertThat(location(answer)).isEqualTo("/");
  }

  private static List<Long> ids(JsonNode page) {
    return page.get("articles").valueStream().map(one -> one.get("id").longValue()).toList();
  }

  @Test
  void everyAddressOfTheContractNeedsASignIn() {
    assertThat(Contract.operations()).hasSizeGreaterThan(7);
    for (String operation : Contract.operations()) {
      String[] parts = operation.split(" ");
      String address = url(parts[1].replace("{id}", "1"));
      HttpResponse<String> answer =
          parts[0].equals("GET") ? browser.get(address) : browser.post(address);
      assertThat(answer.statusCode()).as(operation).isEqualTo(401);
      Contract.check(parts[0], parts[1], answer);
    }
  }

  @Test
  void aSignedInUserReadsTheNews() {
    TestArticle free = article(1, 10, "benfica");
    TestArticle premium = article(2, 5, "porto").premium(true);
    TestStores.saveInDatabase(free, premium);
    signIn();

    // Redis is empty here, so this is PostgreSQL and the storage.
    HttpResponse<String> list = browser.get(url(ARTICLES));
    assertThat(ids(Contract.check("GET", ARTICLES, list))).containsExactly(2L, 1L);
    assertThat(list.headers().allValues("Cache-Control")).hasSize(1);
    assertThat(list.headers().allValues("Content-Security-Policy")).hasSize(1);
    JsonNode one = Contract.check("GET", ARTICLE, browser.get(url(ARTICLES + "/1")));
    assertThat(one.get("opensIn").stringValue()).isEqualTo("app");
    assertThat(one.get("content")).hasSize(TestArticle.BLOCKS.size());
    JsonNode other = Contract.check("GET", ARTICLE, browser.get(url(ARTICLES + "/2")));
    assertThat(other.get("opensIn").stringValue()).isEqualTo("newspaper");
    assertThat(other.get("content").isNull()).isTrue();

    // Now Redis has another title, which shows where the answer comes from.
    TestStores.saveInRedis(free.withTitle("Do Redis"), premium);
    JsonNode page =
        Contract.check("GET", ARTICLES, browser.get(url(ARTICLES + "?club=benfica&limit=1")));
    assertThat(ids(page)).containsExactly(1L);
    assertThat(browser.get(url(ARTICLES + "/1")).body()).contains("Do Redis");

    assertThat(
            ids(
                Contract.check(
                    "GET",
                    ARTICLES,
                    browser.get(url(ARTICLES + "?club=porto&league=primeira-liga")))))
        .containsExactly(2L);
    for (String path :
        List.of("/api/v1/clubs", "/api/v1/leagues", "/api/v1/websites", "/api/v1/me")) {
      HttpResponse<String> answer = browser.get(url(path));
      assertThat(answer.statusCode()).as(path).isEqualTo(200);
      Contract.check("GET", path, answer);
    }
  }

  @Test
  void aPublicBlogIsNoNewspaper() {
    TestStores.saveInDatabase(
        article(3, 1).withUrl("https://someone.blogs.sapo.pt/x"),
        article(4, 2).withUrl("https://desporto.sapo.pt/x"));
    signIn();
    assertThat(ids(Contract.check("GET", ARTICLES, browser.get(url(ARTICLES)))))
        .containsExactly(4L);
  }

  @Test
  void errorsKeepTheirStatusBehindTheSignIn() {
    signIn();
    assertThat(browser.get(url(ARTICLES + "/99")).statusCode()).isEqualTo(404);
    assertThat(browser.get(url(ARTICLES + "?club=nobody")).statusCode()).isEqualTo(400);
    assertThat(browser.get(url("/actuator/health")).statusCode()).isEqualTo(404);
  }

  @Test
  void aLiveMessageOfTheMiddlewareReachesTheUser() throws Exception {
    signIn();
    HttpClient client = HttpClient.newHttpClient();
    try {
      var answer =
          client.send(
              HttpRequest.newBuilder(URI.create(url(ARTICLES + "/live")))
                  .header("Cookie", "__Host-SESSION=" + browser.cookie(url("/"), "__Host-SESSION"))
                  .build(),
              BodyHandlers.ofInputStream());
      assertThat(answer.statusCode()).isEqualTo(200);
      var lines = new BufferedReader(new InputStreamReader(answer.body(), StandardCharsets.UTF_8));
      assertThat(lines.readLine()).isEqualTo("event: ready");

      TestStores.saveInDatabase(article(7, 1, "sporting"));
      TestStores.saveInRedis(article(7, 1, "sporting"));
      TestStores.MIDDLEWARE.convertAndSend(RedisLiveNews.CHANNEL, "{\"type\":\"new\",\"id\":7}");

      String line = lines.readLine();
      while (!line.equals("event: new")) {
        line = lines.readLine();
      }
      JsonNode article =
          Contract.checkSchema("ArticleSummary", lines.readLine().substring("data: ".length()));
      assertThat(article.get("id").longValue()).isEqualTo(7);
    } finally {
      client.shutdownNow();
    }
  }

  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void aSignOutEndsTheLiveStream(CapturedOutput log) throws Exception {
    signIn();
    HttpClient client = HttpClient.newHttpClient();
    try {
      var answer =
          client.send(
              HttpRequest.newBuilder(URI.create(url(ARTICLES + "/live")))
                  .header("Cookie", "__Host-SESSION=" + browser.cookie(url("/"), "__Host-SESSION"))
                  .build(),
              BodyHandlers.ofInputStream());
      var lines = new BufferedReader(new InputStreamReader(answer.body(), StandardCharsets.UTF_8));
      assertThat(lines.readLine()).isEqualTo("event: ready");

      browser.get(url("/api/v1/me"));
      browser.post(url("/api/v1/sign-out"), "X-XSRF-TOKEN", browser.cookie(url("/"), "XSRF-TOKEN"));
      TestStores.saveInDatabase(article(8, 1, "sporting"));
      TestStores.MIDDLEWARE.convertAndSend(RedisLiveNews.CHANNEL, "{\"type\":\"new\",\"id\":8}");

      assertThat(lines.lines()).noneMatch(line -> line.contains("event: new"));
      assertThat(log.getAll()).doesNotContain("Session was invalidated");
    } finally {
      client.shutdownNow();
    }
  }

  @Test
  void afterTheSignOutTheNewsIsClosed() {
    signIn();
    browser.get(url("/api/v1/me"));
    HttpResponse<String> answer =
        browser.post(
            url("/api/v1/sign-out"), "X-XSRF-TOKEN", browser.cookie(url("/"), "XSRF-TOKEN"));
    Contract.check("POST", "/api/v1/sign-out", answer);
    assertThat(answer.statusCode()).isEqualTo(200);
    assertThat(browser.get(url(ARTICLES)).statusCode()).isEqualTo(401);
  }
}
