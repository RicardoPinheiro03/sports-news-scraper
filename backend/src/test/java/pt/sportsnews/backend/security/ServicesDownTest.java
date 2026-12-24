package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

/** The backend starts and answers without Keycloak and without Redis. Nobody listens on port 1. */
@SpringBootTest(
    classes = TestApp.class,
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.server.port=0",
      "app.url=https://news.invalid",
      "app.keycloak.issuer=http://localhost:1/realms/sports-news",
      "app.keycloak.client-secret=made-up-secret",
      "app.session-redis.host=localhost",
      "app.session-redis.port=1",
      "app.session-redis.password=made-up"
    })
class ServicesDownTest {

  private static final ApiDescription API = new ApiDescription();
  private static final String ME = "/api/v1/me";

  @LocalServerPort int port;
  @LocalManagementPort int managementPort;

  private final Browser browser = new Browser();

  private String url(String path) {
    return "http://localhost:" + port + path;
  }

  @Test
  void isStillHealthy() {
    for (String path : new String[] {"", "/liveness", "/readiness"}) {
      String url = "http://localhost:" + managementPort + "/actuator/health" + path;
      assertThat(browser.get(url).statusCode()).as(path).isEqualTo(200);
    }
  }

  @Test
  void aRequestWithoutASignInStillGets401() {
    HttpResponse<String> answer = browser.get(url(ME));
    assertThat(answer.statusCode()).isEqualTo(401);
    API.check("GET", ME, answer);
  }

  @Test
  void aSessionThatCannotBeReadGivesAQuick503() {
    browser.setCookie(url("/"), "__Host-SESSION", "bWFkZS11cA==");
    Instant start = Instant.now();

    assertUnavailable(browser.get(url(ME)));
    assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(10));
  }

  @Test
  void aSignInThatCannotBeSavedGives503() {
    assertUnavailable(browser.get(url("/oauth2/authorization/keycloak")));
  }

  @Test
  void aTokenThatCannotBeCheckedGives503() {
    String token = FakeKeycloak.sign(FakeKeycloak.accessTokenClaims(), FakeKeycloak.newKey());
    assertUnavailable(browser.get(url(ME), "Authorization", "Bearer " + token));
  }

  private static void assertUnavailable(HttpResponse<String> answer) {
    assertThat(answer.statusCode()).isEqualTo(503);
    // The API description has a 503 for the news, with the same form.
    API.check("GET", "/api/v1/clubs", answer);
    assertThat(answer.body()).doesNotContain("localhost", "Exception");
    assertThat(answer.headers().firstValue("Content-Security-Policy")).isPresent();
  }
}
