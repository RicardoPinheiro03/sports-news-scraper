package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static pt.sportsnews.backend.security.Browser.location;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.util.HtmlUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The whole sign-in with a real Keycloak, the real realm file and a real Redis. The test does what
 * a browser does: it reads the pages of Keycloak and sends their forms.
 */
@Testcontainers
@SpringBootTest(classes = TestApp.class, webEnvironment = WebEnvironment.RANDOM_PORT)
class KeycloakTest {

  private static final String APP = "https://news.invalid";
  private static final String ANDROID = "https://android.invalid/callback";
  private static final String REALM = "sports-news";
  private static final String STAND_IN = "google-stand-in";
  private static final String ME = "/api/v1/me";
  private static final String SIGN_OUT = "/api/v1/sign-out";

  private static final int KEYCLOAK_PORT = freePort();
  private static final String PUBLIC = "http://localhost:" + KEYCLOAK_PORT;
  private static final String CLIENT_SECRET = random();
  private static final String GOOGLE_SECRET = random();
  private static final String REDIS_PASSWORD = random();
  private static final String ADMIN_PASSWORD = random();
  private static final ApiDescription API = new ApiDescription();
  private static final JsonMapper JSON = new JsonMapper();
  private static final KeycloakAdmin ADMIN = new KeycloakAdmin(PUBLIC, ADMIN_PASSWORD);

  @Container
  private static final GenericContainer<?> KEYCLOAK =
      new GenericContainer<>("keycloak/keycloak:26.4")
          .withCommand("start-dev", "--import-realm")
          .withCopyFileToContainer(
              MountableFile.forHostPath("keycloak/sports-news-realm.json"),
              "/opt/keycloak/data/import/sports-news-realm.json")
          .withEnv(
              Map.of(
                  "KC_HOSTNAME", PUBLIC,
                  "KC_BOOTSTRAP_ADMIN_USERNAME", "admin",
                  "KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD,
                  "APP_URL", APP,
                  "KEYCLOAK_CLIENT_SECRET", CLIENT_SECRET,
                  "GOOGLE_CLIENT_ID", "made-up-google-client",
                  "GOOGLE_CLIENT_SECRET", GOOGLE_SECRET,
                  "ANDROID_REDIRECT_URL", ANDROID))
          .withExposedPorts(8080)
          .waitingFor(
              Wait.forHttp("/realms/" + REALM)
                  .forPort(8080)
                  .withStartupTimeout(Duration.ofMinutes(3)));

  @Container
  private static final GenericContainer<?> REDIS =
      new GenericContainer<>("redis:8-alpine")
          .withCommand("redis-server", "--requirepass", REDIS_PASSWORD)
          .withExposedPorts(6379);

  static {
    // The issuer in the tokens has the port, so the port must be known before the start.
    KEYCLOAK.setPortBindings(List.of(KEYCLOAK_PORT + ":8080"));
  }

  @DynamicPropertySource
  static void settings(DynamicPropertyRegistry registry) {
    registry.add("management.server.port", () -> 0);
    registry.add("app.url", () -> APP);
    registry.add("app.keycloak.issuer", () -> PUBLIC + "/realms/" + REALM);
    // Another address for the same Keycloak, as inside Docker.
    registry.add(
        "app.keycloak.internal-url",
        () -> "http://127.0.0.1:" + KEYCLOAK_PORT + "/realms/" + REALM);
    registry.add("app.keycloak.client-secret", () -> CLIENT_SECRET);
    registry.add("app.session-redis.host", REDIS::getHost);
    registry.add("app.session-redis.port", REDIS::getFirstMappedPort);
    registry.add("app.session-redis.password", () -> REDIS_PASSWORD);
  }

  /**
   * Tests can't use Google. So a second realm plays Google: only the addresses of the provider
   * change, and the rules of the realm file stay.
   */
  @BeforeAll
  static void replaceGoogle() {
    ADMIN.post(
        "",
        Map.of(
            "realm",
            STAND_IN,
            "enabled",
            true,
            // Without the step that asks for a first and a last name.
            "requiredActions",
            List.of(
                Map.of(
                    "alias", "UPDATE_PASSWORD",
                    "providerId", "UPDATE_PASSWORD",
                    "name", "Update Password",
                    "enabled", true)),
            "clients",
            List.of(
                Map.of(
                    "clientId",
                    "made-up-google-client",
                    "secret",
                    GOOGLE_SECRET,
                    "redirectUris",
                    List.of(PUBLIC + "/realms/" + REALM + "/broker/google/endpoint")))));

    String google = "/" + REALM + "/identity-provider/instances/google";
    ObjectNode provider = (ObjectNode) ADMIN.get(google);
    JsonNode mappers = ADMIN.get(google + "/mappers");
    assertThat(provider.get("providerId").asString()).isEqualTo("google");
    provider.remove("internalId");
    provider.put("providerId", "oidc");
    String inside = "http://localhost:8080/realms/" + STAND_IN + "/protocol/openid-connect";
    ((ObjectNode) provider.get("config"))
        .put("clientSecret", GOOGLE_SECRET)
        .put("clientAuthMethod", "client_secret_post")
        .put("defaultScope", "openid profile email")
        .put("issuer", PUBLIC + "/realms/" + STAND_IN)
        .put("authorizationUrl", PUBLIC + "/realms/" + STAND_IN + "/protocol/openid-connect/auth")
        .put("tokenUrl", inside + "/token")
        .put("jwksUrl", inside + "/certs")
        .put("useJwksUrl", "true")
        .put("validateSignature", "true");
    ADMIN.delete(google);
    ADMIN.post("/" + REALM + "/identity-provider/instances", provider);
    for (JsonNode mapper : mappers) {
      ((ObjectNode) mapper).remove("id");
      ADMIN.post(google + "/mappers", mapper);
    }
  }

  @LocalServerPort int port;

  private Browser browser;
  private String user;
  private String password;

  @BeforeEach
  void newVisitor() {
    browser = new Browser();
    user = "user-" + UUID.randomUUID();
    password = random();
  }

  // Password

  @Test
  void theFirstSignInSetsUpEverythingAndTheNextOneAsksForTheCode() {
    ADMIN.addUser(REALM, user, user + "@example.com", password, true);

    Page setup = enterPassword(startSignIn());
    assertThat(setup.field("totpSecret")).as("must set up the authenticator app").isNotEmpty();
    Phone phone = new Phone(setup.field("totpSecret"));
    Page newPassword = setup.submit(Map.of("totp", phone.nextCode()));
    assertThat(newPassword.html()).contains("name=\"password-new\"");
    password = random();
    Page recovery =
        newPassword.submit(Map.of("password-new", password, "password-confirm", password));
    assertThat(recovery.field("generatedRecoveryAuthnCodes").split(",")).hasSize(12);
    assertInTheApp(recovery.submit(Map.of()));

    HttpResponse<String> me = browser.get(url(ME));
    assertThat(me.statusCode()).isEqualTo(200);
    API.check("GET", ME, me);
    assertThat(me.body()).isEqualTo("{\"name\":\"" + user + "\"}");

    browser = new Browser();
    Page code = enterPassword(startSignIn());
    assertAsksForACode(code);
    assertInTheApp(code.submit(Map.of("otp", phone.nextCode())));
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(200);
  }

  @Test
  void signOutEndsBothSessions() {
    signInForTheFirstTime();
    HttpResponse<String> answer = signOut();

    API.check("POST", SIGN_OUT, answer);
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    String id = ADMIN.users(REALM, user).get(0).get("id").asString();
    assertThat(ADMIN.get("/" + REALM + "/users/" + id + "/sessions")).hasSize(1);

    HttpResponse<String> end =
        browser.get(JSON.readTree(answer.body()).get("redirectTo").asString());
    assertThat(location(end)).isEqualTo(APP + "/");
    assertThat(ADMIN.get("/" + REALM + "/users/" + id + "/sessions")).isEmpty();
    assertAsksForAPassword(startSignIn());
  }

  @Test
  void signOutStillWorksWhenTheIdTokenIsOld() {
    int before = ADMIN.get("/" + REALM).get("accessTokenLifespan").asInt();
    ADMIN.put("/" + REALM, Map.of("accessTokenLifespan", 1));
    try {
      signInForTheFirstTime();
      await().pollDelay(Duration.ofSeconds(3)).until(() -> true);
      HttpResponse<String> answer = signOut();
      HttpResponse<String> end =
          browser.get(JSON.readTree(answer.body()).get("redirectTo").asString());
      assertThat(end.statusCode()).as("no question from Keycloak").isEqualTo(302);
      assertThat(location(end)).isEqualTo(APP + "/");
    } finally {
      ADMIN.put("/" + REALM, Map.of("accessTokenLifespan", before));
    }
  }

  @Test
  void aWrongPasswordDoesNotGetIn() {
    ADMIN.addUser(REALM, user, user + "@example.com", password, false);
    String right = password;
    password = random();

    Page again = enterPassword(startSignIn());

    assertAsksForAPassword(again);
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    password = right;
    assertThat(enterPassword(again).field("totpSecret")).isNotEmpty();
  }

  @Test
  void aWrongCodeDoesNotGetIn() {
    Phone phone = signInForTheFirstTime();
    browser = new Browser();
    Page code = enterPassword(startSignIn());

    Page again = code.submit(Map.of("otp", phone.wrongCode()));

    assertAsksForACode(again);
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    assertInTheApp(again.submit(Map.of("otp", phone.nextCode())));
  }

  @Test
  void nobodyCanSkipTheCode() {
    Phone phone = signInForTheFirstTime();
    // This browser still has the cookies of Keycloak. Every new sign-in needs both steps again.
    assertAsksForACode(enterPassword(startSignIn()));
    assertAsksForAPassword(startSignIn());
    assertInTheApp(enterPassword(startSignIn()).submit(Map.of("otp", phone.nextCode())));

    browser = new Browser();
    assertAsksForACode(enterPassword(startSignIn()));
    assertAsksForAPassword(startSignIn());
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
  }

  @Test
  void nobodyCanSkipTheSetUpOfTheCode() {
    ADMIN.addUser(REALM, user, user + "@example.com", password, false);
    Page setup = enterPassword(startSignIn());
    assertThat(setup.submit(Map.of("totp", "")).field("totpSecret")).isNotEmpty();
    assertThat(setup.submit(Map.of("totp", "", "cancel-aia", "true")).field("totpSecret"))
        .isNotEmpty();

    assertAsksForAPassword(startSignIn());
    assertThat(enterPassword(startSignIn()).field("totpSecret")).isNotEmpty();
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
  }

  @Test
  void aRecoveryCodeWorksOnce() {
    ADMIN.addUser(REALM, user, user + "@example.com", password, false);
    Page setup = enterPassword(startSignIn());
    Page recovery = setup.submit(Map.of("totp", new Phone(setup.field("totpSecret")).nextCode()));
    String first = recovery.field("generatedRecoveryAuthnCodes").split(",")[0];
    assertInTheApp(recovery.submit(Map.of()));

    browser = new Browser();
    Page askForRecovery = otherWay(enterPassword(startSignIn()));
    assertInTheApp(askForRecovery.submit(Map.of("recoveryCodeInput", first)));

    browser = new Browser();
    askForRecovery = otherWay(enterPassword(startSignIn()));
    Page refused = askForRecovery.submit(Map.of("recoveryCodeInput", first));
    assertThat(refused.html()).contains("name=\"recoveryCodeInput\"");
  }

  @Test
  void blocksAnAccountAfterWrongPasswords() {
    String id = ADMIN.addUser(REALM, user, user + "@example.com", password, false);
    String right = password;
    password = random();
    Page page = startSignIn();
    for (int i = 0; i < 5; i++) {
      page = enterPassword(page);
    }
    assertBlocked(id);
    password = right;
    assertAsksForAPassword(enterPassword(page));
  }

  @Test
  void blocksAnAccountAfterWrongCodes() {
    Phone phone = signInForTheFirstTime();
    String id = ADMIN.users(REALM, user).get(0).get("id").asString();
    browser = new Browser();
    Page page = enterPassword(startSignIn());
    for (int i = 0; i < 5 && page.html().contains("name=\"otp\""); i++) {
      page = page.submit(Map.of("otp", phone.wrongCode()));
    }
    assertBlocked(id);
    browser = new Browser();
    assertAsksForAPassword(enterPassword(startSignIn()));
  }

  private static void assertBlocked(String id) {
    await()
        .untilAsserted(() ->
            assertThat(
                    ADMIN
                        .get("/" + REALM + "/attack-detection/brute-force/users/" + id)
                        .get("disabled")
                        .asBoolean())
                .isTrue());
  }

  @Test
  void nobodyCanSignUpOrResetAPassword() {
    Page login = startSignIn();
    assertThat(login.html()).doesNotContain("registration", "reset-credentials");

    String parameters = login.url().substring(login.url().indexOf('?'));
    String realm = PUBLIC + "/realms/" + REALM;
    for (String address :
        List.of(
            realm + "/protocol/openid-connect/registrations" + parameters,
            realm + "/login-actions/registration" + parameters,
            realm + "/login-actions/reset-credentials" + parameters)) {
      Page page = open(address);
      assertThat(page.html())
          .as(address)
          .doesNotContain(
              "name=\"firstName\"", "id=\"kc-register-form\"", "kc-reset-password-form");
    }
  }

  @Test
  void theSignInPageIsInPortugueseAndEnglish() {
    assertThat(startSignIn().html()).contains("Palavra-passe", "lang=\"pt\"");
    browser = new Browser();
    browser.setCookie(PUBLIC, "KEYCLOAK_LOCALE", "en");
    assertThat(startSignIn().html()).contains("Password", "lang=\"en\"");
  }

  // Google

  @Test
  void anUnknownGoogleAccountDoesNotGetIn() {
    ADMIN.addUser(STAND_IN, user, user + "@example.com", password, false);

    Page refused = signInWithGoogle();

    assertThat(refused.html()).contains("Esta conta Google não tem acesso.");
    assertThat(refused.html()).doesNotContain("<form");
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    assertThat(ADMIN.users(REALM, user)).as("no new account").isEmpty();
  }

  @Test
  void aGoogleAccountIsNotLinkedToAPasswordAccountWithTheSameEmail() {
    String id = ADMIN.addUser(REALM, user, user + "@example.com", random(), false);
    ADMIN.addUser(STAND_IN, user, user + "@example.com", password, false);

    assertThat(signInWithGoogle().html()).contains("Esta conta Google não tem acesso.");
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    assertThat(ADMIN.get("/" + REALM + "/users/" + id + "/federated-identity")).isEmpty();
  }

  @Test
  void aPreparedGoogleAccountGetsInWithACode() {
    prepareGoogleAccount();

    Page setup = signInWithGoogle();
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    Phone phone = new Phone(setup.field("totpSecret"));
    Page recovery = setup.submit(Map.of("totp", phone.nextCode()));
    assertInTheApp(recovery.submit(Map.of()));
    assertThat(browser.get(url(ME)).body()).isEqualTo("{\"name\":\"" + user + "\"}");

    browser = new Browser();
    Page code = signInWithGoogle();
    assertAsksForACode(code);
    assertAsksForAPassword(startSignIn());
    // This browser is still signed in at Google. That is not enough.
    code = chooseGoogle();
    assertAsksForACode(code);
    code = code.submit(Map.of("otp", phone.wrongCode()));
    assertAsksForACode(code);
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(401);
    assertInTheApp(code.submit(Map.of("otp", phone.nextCode())));
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(200);
  }

  @Test
  void aGoogleAccountCannotUseAPasswordToo() {
    String id = prepareGoogleAccount();
    signInWithGoogle();
    ADMIN.put(
        "/" + REALM + "/users/" + id + "/reset-password",
        Map.of("type", "password", "value", password, "temporary", false));

    browser = new Browser();
    Page refused = enterPassword(startSignIn());

    assertThat(refused.html()).contains("Esta conta entra com o Google");
    assertThat(refused.html()).doesNotContain("<form");
  }

  @Test
  void wrongCodesAfterGoogleAlsoBlockTheAccount() {
    String id = prepareGoogleAccount();
    Page setup = signInWithGoogle();
    Phone phone = new Phone(setup.field("totpSecret"));
    assertInTheApp(setup.submit(Map.of("totp", phone.nextCode())).submit(Map.of()));

    browser = new Browser();
    Page page = signInWithGoogle();
    for (int i = 0; i < 5 && page.html().contains("name=\"otp\""); i++) {
      page = page.submit(Map.of("otp", phone.wrongCode()));
    }
    assertBlocked(id);
    browser = new Browser();
    assertThat(signInWithGoogle().html()).doesNotContain("name=\"otp\"", "totpSecret");
  }

  @Test
  void aUserCannotLinkAGoogleAccount() throws Exception {
    Phone phone = signInForTheFirstTime();
    String id = ADMIN.users(REALM, user).get(0).get("id").asString();
    String identities = "/" + REALM + "/users/" + id + "/federated-identity";

    // The old way: a link address for the session of the user.
    String nonce = random();
    String session =
        ADMIN.get("/" + REALM + "/users/" + id + "/sessions").get(0).get("id").asString();
    String hash =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(
                        (nonce + session + "sports-news-pwa" + "google")
                            .getBytes(StandardCharsets.UTF_8)));
    HttpResponse<String> link =
        browser.get(
            "%s/realms/%s/broker/google/link?client_id=sports-news-pwa&nonce=%s&hash=%s&redirect_uri=%s"
                .formatted(PUBLIC, REALM, nonce, hash, APP + "/login/oauth2/code/keycloak"));
    assertThat(location(link)).contains("link_error=not_allowed");

    // The new way: an extra step in the sign-in, which the account page uses.
    String start = location(browser.get(url("/oauth2/authorization/keycloak")));
    Page end =
        enterPassword(open(start + "&kc_action=idp_link:google"))
            .submit(Map.of("otp", phone.nextCode()));
    assertInTheApp(end);
    assertThat(ADMIN.get(identities)).isEmpty();
    String account = accountClientId();

    assertThat(
            ADMIN
                .get(
                    "/%s/users/%s/role-mappings/clients/%s/composite".formatted(REALM, id, account))
                .findValuesAsString("name"))
        .containsExactlyInAnyOrder("view-profile", "view-applications");
    assertThat(
            ADMIN.get("/" + REALM + "/authentication/required-actions").findValuesAsString("alias"))
        .doesNotContain("idp_link");
  }

  private static String accountClientId() {
    return ADMIN.get("/" + REALM + "/clients?clientId=account").get(0).get("id").asString();
  }

  // Clients

  @Test
  void theClientOfTheAppIsStrict() {
    String auth = PUBLIC + "/realms/" + REALM + "/protocol/openid-connect/auth";
    String request = "?client_id=sports-news-pwa&response_type=code&scope=openid&redirect_uri=";

    HttpResponse<String> withoutPkce =
        browser.get(auth + request + APP + "/login/oauth2/code/keycloak");
    assertThat(location(withoutPkce)).contains("error=invalid_request", "code_challenge_method");
    assertThat(browser.get(auth + request + APP + "/other").statusCode()).isEqualTo(400);

    ADMIN.addUser(REALM, user, user + "@example.com", password, false);
    for (String client : List.of("sports-news-pwa", "admin-cli", "account-console")) {
      Map<String, String> form =
          new HashMap<>(
              Map.of(
                  "grant_type", "password",
                  "client_id", client,
                  "username", user,
                  "password", password));
      if (client.equals("sports-news-pwa")) {
        form.put("client_secret", CLIENT_SECRET);
      }
      assertThat(token(form).statusCode()).as(client).isBetween(400, 401);
    }
  }

  @Test
  void theAndroidClientIsReadyButOff() throws Exception {
    Phone phone = signInForTheFirstTime();
    browser = new Browser();
    String verifier = random() + random();
    String challenge =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.UTF_8)));
    String auth =
        PUBLIC
            + "/realms/"
            + REALM
            + "/protocol/openid-connect/auth?client_id=sports-news-android&response_type=code"
            + "&scope=openid&redirect_uri="
            + ANDROID;
    assertThat(browser.get(auth).statusCode()).as("off").isEqualTo(400);

    ObjectNode client =
        (ObjectNode) ADMIN.get("/" + REALM + "/clients?clientId=sports-news-android").get(0);
    String clientPath = "/" + REALM + "/clients/" + client.get("id").asString();
    ADMIN.put(clientPath, client.put("enabled", true));
    try {
      assertThat(location(browser.get(auth))).contains("error=invalid_request");
      Page login = open(auth + "&code_challenge_method=S256&code_challenge=" + challenge);
      Page end = enterPassword(login).submit(Map.of("otp", phone.nextCode()));
      assertThat(end.url()).startsWith(ANDROID);
      HttpResponse<String> tokens =
          token(
              Map.of(
                  "grant_type",
                  "authorization_code",
                  "client_id",
                  "sports-news-android",
                  "redirect_uri",
                  ANDROID,
                  "code_verifier",
                  verifier,
                  "code",
                  end.url().replaceAll(".*[?&]code=([^&]+).*", "$1")));
      JsonNode answer = JSON.readTree(tokens.body());

      HttpResponse<String> me =
          new Browser()
              .get(url(ME), "Authorization", "Bearer " + answer.get("access_token").asString());
      API.check("GET", ME, me);
      assertThat(me.body()).isEqualTo("{\"name\":\"" + user + "\"}");
      assertThat(
              new Browser()
                  .get(url(ME), "Authorization", "Bearer " + answer.get("id_token").asString())
                  .statusCode())
          .as("an ID token is not an access token")
          .isEqualTo(401);
    } finally {
      ADMIN.put(clientPath, client.put("enabled", false));
    }
  }

  private static HttpResponse<String> token(Map<String, String> form) {
    return new Browser()
        .submit(PUBLIC + "/realms/" + REALM + "/protocol/openid-connect/token", form);
  }

  // Sessions

  @Test
  void theSessionRedisKeepsOnlyTheIdToken() throws Exception {
    signInForTheFirstTime();
    String id =
        new String(
            Base64.getDecoder().decode(browser.cookie(url("/"), "__Host-SESSION")),
            StandardCharsets.UTF_8);
    String key = "spring:session:sessions:" + id;

    assertThat(Long.parseLong(redis("TTL", key)))
        .isBetween(Duration.ofHours(11).toSeconds(), Duration.ofHours(12).toSeconds());
    Matcher tokens =
        Pattern.compile("eyJ[\\w-]+\\.(eyJ[\\w-]+)\\.[\\w-]+").matcher(redis("HGETALL", key));
    assertThat(tokens.results().map(token -> payload(token.group(1)).get("typ").asString()))
        .isNotEmpty()
        .containsOnly("ID");
  }

  private static JsonNode payload(String part) {
    return JSON.readTree(Base64.getUrlDecoder().decode(part));
  }

  private static String redis(String... command) throws Exception {
    String[] all = new String[command.length + 4];
    System.arraycopy(
        new String[] {"redis-cli", "--no-auth-warning", "-a", REDIS_PASSWORD}, 0, all, 0, 4);
    System.arraycopy(command, 0, all, 4, command.length);
    return REDIS.execInContainer(all).getStdout().strip();
  }

  // Steps

  private String url(String path) {
    return "http://localhost:" + port + path;
  }

  private Page startSignIn() {
    return open(url("/oauth2/authorization/keycloak"));
  }

  private Page enterPassword(Page login) {
    return login.submit(Map.of("username", user, "password", password));
  }

  private Phone signInForTheFirstTime() {
    ADMIN.addUser(REALM, user, user + "@example.com", password, false);
    Page setup = enterPassword(startSignIn());
    Phone phone = new Phone(setup.field("totpSecret"));
    assertInTheApp(setup.submit(Map.of("totp", phone.nextCode())).submit(Map.of()));
    assertThat(browser.get(url(ME)).statusCode()).isEqualTo(200);
    return phone;
  }

  private HttpResponse<String> signOut() {
    return browser.post(url(SIGN_OUT), "X-XSRF-TOKEN", browser.cookie(url("/"), "XSRF-TOKEN"));
  }

  /** An account without a password, with the link that the owner adds in the admin console. */
  private String prepareGoogleAccount() {
    String googleId = ADMIN.addUser(STAND_IN, user, user + "@example.com", password, false);
    String id = ADMIN.addUser(REALM, user);
    ADMIN.post(
        "/" + REALM + "/users/" + id + "/federated-identity/google",
        Map.of("userId", googleId, "userName", user));
    return id;
  }

  private Page signInWithGoogle() {
    return enterPassword(chooseGoogle());
  }

  private Page chooseGoogle() {
    Matcher link =
        Pattern.compile("id=\"social-google\"[^>]*href=\"([^\"]+)\"").matcher(startSignIn().html());
    assertThat(link.find()).isTrue();
    return open(PUBLIC + HtmlUtils.htmlUnescape(link.group(1)));
  }

  /** "Try another way", and then the recovery code. */
  private static Page otherWay(Page code) {
    Page choice = code.submit(Map.of("tryAnotherWay", "on"));
    Matcher buttons =
        Pattern.compile("name=\"authenticationExecution\" value=\"([^\"]+)\"")
            .matcher(choice.html());
    List<String> ways = buttons.results().map(button -> button.group(1)).toList();
    assertThat(ways).as("the app and the recovery codes").hasSize(2);
    return choice.submit(Map.of("authenticationExecution", ways.get(1)));
  }

  private static void assertAsksForAPassword(Page page) {
    assertThat(page.html()).contains("name=\"password\"");
  }

  private static void assertAsksForACode(Page page) {
    assertThat(page.html()).contains("name=\"otp\"").doesNotContain("totpSecret");
  }

  private static void assertInTheApp(Page page) {
    assertThat(page.url()).isEqualTo("/");
  }

  private Page open(String address) {
    return follow(browser.get(address), address);
  }

  /** Follows redirects between Keycloak and the backend, until a page or the end of the sign-in. */
  private Page follow(HttpResponse<String> answer, String address) {
    String current = address;
    HttpResponse<String> last = answer;
    while (last.statusCode() == 302 || last.statusCode() == 303) {
      // The frontend's web server gives the callback to the backend.
      current = location(last);
      if (current.startsWith(APP + "/login/")) {
        current = url(current.substring(APP.length()));
      }
      if (!current.startsWith("http://localhost:")) {
        return new Page(current, "");
      }
      last = browser.get(current);
    }
    return new Page(current, last.body());
  }

  /** A page of Keycloak, or only its address when it is outside of Keycloak and the backend. */
  private final class Page {

    private final String url;
    private final String html;

    Page(String url, String html) {
      this.url = url;
      this.html = html;
    }

    String url() {
      return url;
    }

    String html() {
      return html;
    }

    /** The value of a hidden field. */
    String field(String name) {
      String value = hiddenFields(html).get(name);
      assertThat(value).as("%s in %s", name, html).isNotNull();
      return value;
    }

    /** Fills in the form, with its hidden fields, and sends it. */
    Page submit(Map<String, String> values) {
      // The choice between two ways has its own small form next to the main one.
      String form =
          Arrays.stream(html.split("(?=<form)"))
              .filter(part -> part.startsWith("<form"))
              .filter(part -> part.contains("tryAnotherWay") == values.containsKey("tryAnotherWay"))
              .findFirst()
              .orElseThrow(() -> new AssertionError("no form in " + url + ": " + html));
      Matcher action = Pattern.compile("action=\"([^\"]+)\"").matcher(form);
      assertThat(action.find()).isTrue();
      Map<String, String> all = new HashMap<>(hiddenFields(form));
      all.putAll(values);
      String address = HtmlUtils.htmlUnescape(action.group(1));
      return follow(browser.submit(address, all), address);
    }

    private static Map<String, String> hiddenFields(String html) {
      Map<String, String> fields = new HashMap<>();
      Matcher inputs = Pattern.compile("<input[^>]*type=\"hidden\"[^>]*>").matcher(html);
      while (inputs.find()) {
        Matcher name = Pattern.compile("name=\"([^\"]*)\"").matcher(inputs.group());
        Matcher value = Pattern.compile("value=\"([^\"]*)\"").matcher(inputs.group());
        if (name.find()) {
          fields.put(name.group(1), value.find() ? HtmlUtils.htmlUnescape(value.group(1)) : "");
        }
      }
      return fields;
    }
  }

  private static String random() {
    return "made-up-" + UUID.randomUUID();
  }

  private static int freePort() {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }
}
