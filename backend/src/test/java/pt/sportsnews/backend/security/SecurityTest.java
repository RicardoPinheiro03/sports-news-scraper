package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static pt.sportsnews.backend.security.Browser.location;
import static pt.sportsnews.backend.security.Browser.setCookies;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import java.net.URI;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.session.MapSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.config.annotation.web.http.EnableSpringHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.util.UriComponentsBuilder;
import pt.sportsnews.backend.web.Contract;

/** The rules for browsers, apps and the health page, with a fake Keycloak. */
@SpringBootTest(
    classes = {TestApp.class, SecurityTest.SessionsInMemory.class},
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "management.server.port=0",
      "app.url=https://news.invalid",
      "app.keycloak.client-secret=made-up-secret",
      "app.session-redis.host=localhost",
      "app.session-redis.password=made-up"
    })
class SecurityTest {

  private static final FakeKeycloak KEYCLOAK = new FakeKeycloak();
  private static final String ME = "/api/v1/me";
  private static final String SIGN_OUT = "/api/v1/sign-out";

  @EnableSpringHttpSession
  static class SessionsInMemory {
    @Bean
    Map<String, Session> sessions() {
      return new ConcurrentHashMap<>();
    }

    @Bean
    MapSessionRepository sessionRepository(Map<String, Session> sessions) {
      return new MapSessionRepository(sessions);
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
  @LocalManagementPort int managementPort;
  @Autowired MapSessionRepository sessions;

  private final Browser browser = new Browser();

  private String url(String path) {
    return "http://localhost:" + port + path;
  }

  private Map<String, String> startSignIn() {
    HttpResponse<String> start = browser.get(url("/oauth2/authorization/keycloak"));
    assertThat(start.statusCode()).isEqualTo(302);
    assertThat(location(start)).startsWith(FakeKeycloak.ISSUER + "/protocol/openid-connect/auth?");
    return UriComponentsBuilder.fromUri(URI.create(location(start)))
        .build()
        .getQueryParams()
        .toSingleValueMap();
  }

  /** Signs in with an ID token that the test can change, and gives the answer of the callback. */
  private HttpResponse<String> signIn(UnaryOperator<JWTClaimsSet.Builder> change) {
    Map<String, String> request = startSignIn();
    KEYCLOAK.idToken =
        FakeKeycloak.sign(
            change.apply(FakeKeycloak.idTokenClaims(request.get("nonce"))), KEYCLOAK.key);
    return callback(request.get("state"));
  }

  private HttpResponse<String> callback(String state) {
    return browser.get(url("/login/oauth2/code/keycloak?code=made-up-code&state=" + state));
  }

  private void signIn() {
    HttpResponse<String> answer = signIn(claims -> claims);
    assertThat(answer.statusCode()).isEqualTo(302);
    assertThat(location(answer)).isEqualTo("/");
  }

  private String sessionCookie() {
    return browser.cookie(url("/"), "__Host-SESSION");
  }

  private String csrfToken() {
    browser.get(url(ME));
    return browser.cookie(url("/"), "XSRF-TOKEN");
  }

  private static String[] bearer(String token) {
    return new String[] {"Authorization", "Bearer " + token};
  }

  // Without a sign-in

  @Test
  void everyAddressNeedsASignIn() {
    Contract.check("GET", ME, browser.get(url(ME)));
    Contract.check("POST", SIGN_OUT, browser.post(url(SIGN_OUT)));
    for (String path :
        List.of(
            "/",
            "/api/v1/test",
            "/unknown",
            "/login",
            "/logout",
            "/error",
            "/actuator",
            "/actuator/health",
            "/actuator/health/liveness",
            "/login/oauth2/code/other",
            "/oauth2/authorization",
            "/oauth2/authorization/other")) {
      HttpResponse<String> answer = browser.get(url(path));
      assertThat(answer.statusCode()).as(path).isEqualTo(401);
      Contract.check("GET", ME, answer);
      assertThat(answer.headers().firstValue("Location")).isEmpty();
    }
    assertThat(sessionCookie()).as("no session without a sign-in").isNull();
  }

  @Test
  void aChangeWithoutASessionNeedsASignInAlsoWithACsrfToken() {
    String token = csrfToken();
    assertThat(token).isNotEmpty();
    Contract.check("POST", SIGN_OUT, browser.post(url(SIGN_OUT), "X-XSRF-TOKEN", token));
    assertThat(browser.post(url(SIGN_OUT), "X-XSRF-TOKEN", token).statusCode()).isEqualTo(401);
    assertThat(browser.post(url(SIGN_OUT)).statusCode()).isEqualTo(401);
  }

  @Test
  void anUnknownSessionCookieIsNotASignIn() {
    browser.setCookie(url("/"), "__Host-SESSION", "bWFkZS11cA==");
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
  }

  @Test
  void otherSitesGetNoAccess() {
    HttpResponse<String> answer =
        browser.send(
            "OPTIONS",
            url(ME),
            BodyPublishers.noBody(),
            "Origin",
            "https://other.invalid",
            "Access-Control-Request-Method",
            "GET");
    assertThat(answer.headers().map()).doesNotContainKey("access-control-allow-origin");
    signIn();
    answer = browser.get(url(ME), "Origin", "https://other.invalid");
    assertThat(answer.headers().map()).doesNotContainKey("access-control-allow-origin");
  }

  @Test
  void eachAnswerHasTheSecurityHeaders() {
    signIn();
    for (HttpResponse<String> answer :
        List.of(
            browser.get(url(ME)),
            new Browser().get(url(ME)),
            browser.get(url(ME), bearer("wrong")),
            browser.get(url(ME), bearer(KEYCLOAK.accessToken(claims -> claims))),
            browser.post(url(SIGN_OUT)))) {
      Map<String, List<String>> headers = answer.headers().map();
      assertThat(headers)
          .containsEntry(
              "content-security-policy", List.of("default-src 'none'; frame-ancestors 'none'"))
          .containsEntry("x-content-type-options", List.of("nosniff"))
          .containsEntry("referrer-policy", List.of("no-referrer"));
      assertThat(headers.get("strict-transport-security").getFirst())
          .startsWith("max-age=31536000");
      assertThat(headers.get("cache-control").getFirst()).contains("no-store");
    }
  }

  // Sign-in in the browser

  @Test
  void startsTheSignInAtKeycloak() {
    Map<String, String> request = startSignIn();

    assertThat(request)
        .containsEntry("client_id", "sports-news-pwa")
        .containsEntry("response_type", "code")
        .containsEntry("code_challenge_method", "S256")
        .containsEntry("scope", "openid%20profile")
        .containsKeys("state", "nonce", "code_challenge");
    assertThat(request.get("redirect_uri"))
        .isEqualTo("https://news.invalid/login/oauth2/code/keycloak");
  }

  @Test
  void theAppAddressDoesNotComeFromTheRequest() {
    HttpResponse<String> start =
        browser.get(url("/oauth2/authorization/keycloak"), "X-Forwarded-Host", "evil.invalid");
    assertThat(location(start)).contains("https://news.invalid/").doesNotContain("evil");
  }

  @Test
  void signsIn() {
    startSignIn();
    String before = sessionCookie();
    HttpResponse<String> answer = signIn(claims -> claims);

    assertThat(location(answer)).isEqualTo("/");
    assertThat(sessionCookie()).as("a new session id after the sign-in").isNotEqualTo(before);
    assertThat(setCookies(answer))
        .filteredOn(cookie -> cookie.startsWith("__Host-SESSION="))
        .singleElement()
        .asString()
        .contains("; Path=/", "; Secure", "; HttpOnly", "; SameSite=Lax", "; Max-Age=604800")
        .doesNotContain("Domain");
    assertThat(KEYCLOAK.lastTokenRequest).contains("code=made-up-code", "code_verifier=");
    assertThat(KEYCLOAK.lastTokenLogin)
        .isEqualTo(
            "Basic "
                + Base64.getEncoder().encodeToString("sports-news-pwa:made-up-secret".getBytes()));
    assertThat(browser.get(url("/api/v1/test")).body()).isEqualTo("{\"news\":\"yes\"}");
  }

  @Test
  void theSessionEndsAfterTheIdleTime() {
    startSignIn();
    assertThat(currentSession().getMaxInactiveInterval()).isEqualTo(Duration.ofMinutes(30));
    signIn();
    assertThat(currentSession().getMaxInactiveInterval()).isEqualTo(Duration.ofHours(12));
  }

  private Session currentSession() {
    return sessions.findById(new String(Base64.getDecoder().decode(sessionCookie())));
  }

  @Test
  void theSessionEndsAfterTheMaximumAge() {
    Instant limit = Instant.now().minus(Duration.ofDays(7));

    signIn(claims -> claims.issueTime(Date.from(limit.plusSeconds(60))));
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(200);

    signIn(claims -> claims.issueTime(Date.from(limit.minusSeconds(60))));
    Contract.check("GET", ME, browser.get(url(ME)));
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    assertThat(browser.post(url(SIGN_OUT)).statusCode()).isEqualTo(401);

    signIn();
    assertThat(browser.get(url(ME)).statusCode()).as("a new sign-in helps").isEqualTo(200);
  }

  static Stream<Arguments> wrongIdTokens() {
    return Stream.of(
        Arguments.of("issuer", change(claims -> claims.issuer("https://other.invalid"))),
        Arguments.of("audience", change(claims -> claims.audience("other"))),
        Arguments.of("nonce", change(claims -> claims.claim("nonce", "other"))),
        Arguments.of(
            "expiry", change(claims -> claims.expirationTime(new Date(1_700_000_000_000L)))));
  }

  private static UnaryOperator<JWTClaimsSet.Builder> change(
      UnaryOperator<JWTClaimsSet.Builder> change) {
    return change;
  }

  @ParameterizedTest(name = "wrong {0}")
  @MethodSource("wrongIdTokens")
  void refusesAWrongIdToken(String name, UnaryOperator<JWTClaimsSet.Builder> change) {
    assertFailed(signIn(change));
  }

  @Test
  void refusesAnIdTokenWithAWrongSignature() {
    Map<String, String> request = startSignIn();
    KEYCLOAK.idToken =
        FakeKeycloak.sign(FakeKeycloak.idTokenClaims(request.get("nonce")), FakeKeycloak.newKey());
    assertFailed(callback(request.get("state")));
  }

  @Test
  void refusesACallbackThatThisBrowserDidNotStart() {
    startSignIn();
    assertFailed(callback("other"));
  }

  @Test
  void goesBackToTheAppWhenKeycloakRefuses() {
    String state = startSignIn().get("state");
    assertFailed(
        browser.get(url("/login/oauth2/code/keycloak?error=access_denied&state=" + state)));
  }

  private void assertFailed(HttpResponse<String> callback) {
    assertThat(callback.statusCode()).isEqualTo(302);
    assertThat(location(callback)).isEqualTo("/?signin=failed");
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
  }

  @Test
  void aSignedInUserDoesNotNeedKeycloak() {
    signIn();
    int before = KEYCLOAK.requests.get();
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(200);
    assertThat(browser.post(url(SIGN_OUT), "X-XSRF-TOKEN", csrfToken()).statusCode())
        .isEqualTo(200);
    assertThat(KEYCLOAK.requests).hasValue(before);
  }

  // The user

  @Test
  void showsTheNameAndSetsTheCsrfCookie() {
    signIn();
    browser.deleteCookie(url("/"), "XSRF-TOKEN");
    HttpResponse<String> answer = browser.get(url(ME));

    Contract.check("GET", ME, answer);
    assertThat(answer.body()).isEqualTo("{\"name\":\"Ana Inventada\"}");
    assertThat(setCookies(answer))
        .filteredOn(cookie -> cookie.startsWith("XSRF-TOKEN="))
        .singleElement()
        .asString()
        .contains("; Path=/", "; Secure", "; SameSite=Lax")
        .doesNotContain("HttpOnly");
  }

  @Test
  void theNameIsNeverEmpty() {
    signIn(claims -> claims.claim("name", " "));
    assertThat(browser.get(url(ME)).body()).isEqualTo("{\"name\":\"ana\"}");

    signIn(claims -> claims.claim("name", null).claim("preferred_username", ""));
    assertThat(browser.get(url(ME)).body()).isEqualTo("{\"name\":\"made-up-id\"}");
  }

  // CSRF

  @Test
  void aChangeNeedsTheCsrfToken() {
    signIn();
    String token = csrfToken();

    HttpResponse<String> missing = browser.post(url(SIGN_OUT));
    assertThat(missing.statusCode()).isEqualTo(403);
    Contract.check("POST", SIGN_OUT, missing);
    HttpResponse<String> wrong = browser.post(url(SIGN_OUT), "X-XSRF-TOKEN", "wrong");
    assertThat(wrong.statusCode()).isEqualTo(403);
    Contract.check("POST", SIGN_OUT, wrong);
    assertThat(browser.post(url("/api/v1/test")).statusCode()).isEqualTo(403);

    assertThat(browser.post(url("/api/v1/test"), "X-XSRF-TOKEN", token).statusCode())
        .isEqualTo(200);
  }

  @Test
  void aSignInGivesANewCsrfToken() {
    String before = csrfToken();
    signIn();
    assertThat(csrfToken()).isNotEmpty().isNotEqualTo(before);
  }

  // Sign-out

  @Test
  void signsOut() {
    signIn();
    String oldSession = sessionCookie();
    HttpResponse<String> answer = browser.post(url(SIGN_OUT), "X-XSRF-TOKEN", csrfToken());

    assertThat(answer.statusCode()).isEqualTo(200);
    Contract.check("POST", SIGN_OUT, answer);
    assertThat(answer.body())
        .isEqualTo(
            "{\"redirectTo\":\"%s/protocol/openid-connect/logout?id_token_hint=%s&post_logout_redirect_uri=%s\"}"
                .formatted(FakeKeycloak.ISSUER, KEYCLOAK.idToken, "https%3A%2F%2Fnews.invalid%2F"));
    assertThat(setCookies(answer))
        .anySatisfy(cookie ->
            assertThat(cookie).startsWith("__Host-SESSION=;").contains("Max-Age=0", "Secure"));
    assertThat(sessionCookie()).isNull();

    browser.setCookie(url("/"), "__Host-SESSION", oldSession);
    assertThat(browser.get(url(ME)).statusCode()).as("the old session is gone").isEqualTo(401);
  }

  // Apps with a token

  @Test
  void anAppCanUseAToken() {
    HttpResponse<String> answer =
        browser.get(url(ME), bearer(KEYCLOAK.accessToken(claims -> claims)));

    assertThat(answer.body()).isEqualTo("{\"name\":\"Ana Inventada\"}");
    Contract.check("GET", ME, answer);
    assertThat(setCookies(answer)).isEmpty();
    assertThat(
            browser
                .post(url("/api/v1/test"), bearer(KEYCLOAK.accessToken(claims -> claims)))
                .statusCode())
        .as("no CSRF token needed")
        .isEqualTo(200);
  }

  static Stream<Arguments> wrongAccessTokens() {
    return Stream.of(
        Arguments.of(
            "issuer", KEYCLOAK.accessToken(claims -> claims.issuer("https://other.invalid"))),
        Arguments.of("audience", KEYCLOAK.accessToken(claims -> claims.audience("other"))),
        Arguments.of(
            "missing audience", KEYCLOAK.accessToken(claims -> claims.audience((String) null))),
        Arguments.of(
            "expiry",
            KEYCLOAK.accessToken(
                claims -> claims.expirationTime(Date.from(Instant.now().minusSeconds(120))))),
        Arguments.of("missing expiry", KEYCLOAK.accessToken(claims -> claims.expirationTime(null))),
        Arguments.of(
            "signature",
            FakeKeycloak.sign(FakeKeycloak.accessTokenClaims(), FakeKeycloak.newKey())),
        Arguments.of(
            "missing signature",
            new PlainJWT(FakeKeycloak.accessTokenClaims().build()).serialize()),
        Arguments.of("format", "made-up"),
        Arguments.of("empty token", ""));
  }

  @ParameterizedTest(name = "wrong {0}")
  @MethodSource("wrongAccessTokens")
  void refusesAWrongTokenAlsoWithASession(String name, String token) {
    HttpResponse<String> answer = browser.get(url(ME), bearer(token));
    assertThat(answer.statusCode()).isEqualTo(401);
    Contract.check("GET", ME, answer);
    assertThat(answer.headers().firstValue("WWW-Authenticate")).contains("Bearer");

    signIn();
    assertThat(browser.get(url(ME), bearer(token)).statusCode()).isEqualTo(401);
    assertThat(browser.get(url(ME)).statusCode()).as("the session still works").isEqualTo(200);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Bearer", "bearer wrong", "Bearer: wrong", "BEARER\twrong"})
  void aStrangeBearerHeaderIsNotAWayAroundTheCsrfCheck(String header) {
    signIn();
    assertThat(browser.post(url("/api/v1/test"), "Authorization", header).statusCode())
        .isEqualTo(401);
  }

  @Test
  void otherAuthorizationHeadersChangeNothing() {
    signIn();
    assertThat(browser.post(url("/api/v1/test"), "Authorization", "Basic YTpi").statusCode())
        .isEqualTo(403);
    assertThat(
            browser
                .get(url(ME) + "?access_token=" + KEYCLOAK.accessToken(claims -> claims))
                .statusCode())
        .isEqualTo(200);
    assertThat(
            new Browser()
                .get(url(ME) + "?access_token=" + KEYCLOAK.accessToken(claims -> claims))
                .statusCode())
        .isEqualTo(401);
  }

  @Test
  void anAppCannotUseTheSignOutOfTheBrowser() {
    signIn();
    String csrf = csrfToken();
    HttpResponse<String> answer =
        browser.post(
            url(SIGN_OUT),
            "Authorization",
            "Bearer " + KEYCLOAK.accessToken(claims -> claims),
            "X-XSRF-TOKEN",
            csrf);

    assertThat(answer.statusCode()).isEqualTo(401);
    Contract.check("POST", SIGN_OUT, answer);
    assertThat(browser.get(url(ME)).statusCode()).as("the session still works").isEqualTo(200);
  }

  @Test
  void theLiveStreamWorksForBothKindsOfSignIn() {
    signIn();
    assertThat(browser.get(url("/api/v1/test/live")).body()).contains("hello");
    assertThat(
            new Browser()
                .get(url("/api/v1/test/live"), bearer(KEYCLOAK.accessToken(claims -> claims)))
                .body())
        .contains("hello");
  }

  // The health page

  @Test
  void theHealthPageIsOnlyOnItsOwnPort() {
    String management = "http://localhost:" + managementPort;
    for (String path :
        List.of("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")) {
      HttpResponse<String> answer = browser.get(management + path);
      assertThat(answer.statusCode()).as(path).isEqualTo(200);
      assertThat(answer.body())
          .startsWith("{")
          .contains("\"status\":\"UP\"")
          .doesNotContain("components");
    }
    for (String path : List.of("/actuator", "/actuator/env", "/actuator/beans", ME)) {
      assertThat(browser.get(management + path).statusCode()).as(path).isNotEqualTo(200);
    }

    signIn();
    assertThat(browser.get(url("/actuator/health")).statusCode()).isEqualTo(404);
  }
}
