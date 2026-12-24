package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Keycloak accepts connections, but never answers. */
@SpringBootTest(
    classes = TestApp.class,
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.server.port=0",
      "app.url=https://news.invalid",
      "app.keycloak.issuer=" + FakeKeycloak.ISSUER,
      "app.keycloak.client-secret=made-up-secret",
      "app.session-redis.host=localhost",
      "app.session-redis.port=1",
      "app.session-redis.password=made-up"
    })
class SilentKeycloakTest {

  private static final Duration LIMIT = Duration.ofSeconds(15);
  private static final ServerSocket SILENT = open();

  private static ServerSocket open() {
    try {
      return new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @DynamicPropertySource
  static void settings(DynamicPropertyRegistry registry) {
    registry.add(
        "app.keycloak.internal-url",
        () -> "http://localhost:" + SILENT.getLocalPort() + "/realms/sports-news");
  }

  @AfterAll
  static void close() throws IOException {
    SILENT.close();
  }

  @LocalServerPort int port;
  @Autowired JwtDecoderFactory<ClientRegistration> idTokens;
  @Autowired ClientRegistrationRepository clients;

  @Test
  void anAppDoesNotWaitLongForItsAnswer() {
    String token = FakeKeycloak.sign(FakeKeycloak.accessTokenClaims(), FakeKeycloak.newKey());
    Instant start = Instant.now();

    HttpResponse<String> answer =
        new Browser()
            .get("http://localhost:" + port + "/api/v1/me", "Authorization", "Bearer " + token);

    assertThat(answer.statusCode()).isEqualTo(503);
    assertThat(Duration.between(start, Instant.now())).isLessThan(LIMIT);
  }

  @Test
  void aSignInDoesNotWaitLongForTheKeys() {
    String token = FakeKeycloak.sign(FakeKeycloak.idTokenClaims("made-up"), FakeKeycloak.newKey());
    var decoder = idTokens.createDecoder(clients.findByRegistrationId("keycloak"));
    Instant start = Instant.now();

    assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    assertThat(Duration.between(start, Instant.now())).isLessThan(LIMIT);
  }
}
