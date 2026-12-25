package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import pt.sportsnews.backend.web.Contract;

/** The app with {@code SIGN_IN_REQUIRED=false}: everybody reads the news, and nothing else. */
@SpringBootTest(
    classes = {TestApp.class, SecurityTest.SessionsInMemory.class, OpenNewsTest.News.class},
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.server.port=0",
      "app.url=https://news.invalid",
      "app.sign-in-required=false",
      "app.keycloak.client-secret=made-up-secret",
      "app.session-redis.host=localhost",
      "app.session-redis.password=made-up"
    })
class OpenNewsTest {

  private static final FakeKeycloak KEYCLOAK = new FakeKeycloak();
  private static final Set<String> CLOSED =
      Set.of("GET /api/v1/articles/live", "GET /api/v1/me", "POST /api/v1/sign-out");

  @RestController
  static class News {
    @GetMapping({
      "/api/v1/articles",
      "/api/v1/articles/{id}",
      "/api/v1/clubs",
      "/api/v1/leagues",
      "/api/v1/websites"
    })
    String news() {
      return "news";
    }
  }

  @DynamicPropertySource
  static void keycloak(DynamicPropertyRegistry registry) {
    registry.add("app.keycloak.issuer", () -> FakeKeycloak.ISSUER);
    registry.add("app.keycloak.internal-url", KEYCLOAK::internalUrl);
  }

  @AfterAll
  static void stop() {
    KEYCLOAK.close();
  }

  @LocalServerPort int port;
  private final Browser browser = new Browser();

  private String url(String path) {
    return "http://localhost:" + port + path;
  }

  @Test
  void aStrangerReadsTheNewsButNotTheRest() {
    assertThat(Contract.operations()).containsAll(CLOSED);
    for (String operation : Contract.operations()) {
      String[] parts = operation.split(" ");
      String address = url(parts[1].replace("{id}", "1"));
      HttpResponse<String> answer =
          parts[0].equals("GET") ? browser.get(address) : browser.post(address);
      assertThat(answer.statusCode())
          .as(operation)
          .isEqualTo(CLOSED.contains(operation) ? 401 : 200);
    }
    assertThat(browser.cookie(url("/"), "__Host-SESSION")).as("no session").isNull();
  }

  @Test
  void everyOtherAddressStaysClosed() {
    for (String path :
        List.of(
            "/",
            "/api/v1/test",
            "/api/v1/articles/",
            "/api/v1/articles/1/text",
            "/api/v1/articles/x",
            "/api/v1/clubs/1",
            "/actuator/health")) {
      assertThat(browser.get(url(path)).statusCode()).as(path).isEqualTo(401);
    }
  }

  @Test
  void aStrangerCanOnlyRead() {
    for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
      assertThat(
              browser.send(method, url("/api/v1/articles"), BodyPublishers.noBody()).statusCode())
          .as(method)
          .isEqualTo(401);
    }
  }

  @Test
  void aWrongTokenIsStillRefused() {
    assertThat(browser.get(url("/api/v1/articles"), "Authorization", "Bearer wrong").statusCode())
        .isEqualTo(401);
  }

  @Test
  void theSignInStillWorks() {
    assertThat(KEYCLOAK.signIn(browser, url("")).statusCode()).isEqualTo(302);
    assertThat(browser.get(url("/api/v1/me")).statusCode()).isEqualTo(200);
    assertThat(browser.get(url("/api/v1/articles")).statusCode()).isEqualTo(200);
  }
}
