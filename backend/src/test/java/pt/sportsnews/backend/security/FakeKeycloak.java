package pt.sportsnews.backend.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.springframework.web.util.UriComponentsBuilder;

/** Gives keys and tokens like Keycloak, on two addresses: a public and an internal one. */
public final class FakeKeycloak implements AutoCloseable {

  /** Nobody listens on the public address, so only the browser can use it. */
  public static final String ISSUER = "https://sign-in.invalid/realms/sports-news";

  static final String CLIENT = "sports-news-pwa";

  final RSAKey key = newKey();
  final AtomicInteger requests = new AtomicInteger();
  volatile String idToken;
  volatile String lastTokenRequest;
  volatile String lastTokenLogin;
  private final HttpServer server;

  public FakeKeycloak() {
    try {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    String path = "/realms/sports-news/protocol/openid-connect";
    server.createContext(
        path + "/certs", exchange -> answer(exchange, new JWKSet(key.toPublicJWK()).toString()));
    server.createContext(
        path + "/token",
        exchange -> {
          lastTokenLogin = exchange.getRequestHeaders().getFirst("Authorization");
          lastTokenRequest =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          answer(
              exchange,
              """
              {"access_token":"made-up-access-token","refresh_token":"made-up-refresh-token",
               "token_type":"Bearer","expires_in":300,"id_token":"%s"}
              """
                  .formatted(idToken));
        });
    server.start();
  }

  /** Signs in like a browser. The code is what a real Keycloak would give after its pages. */
  public HttpResponse<String> signIn(Browser browser, String app) {
    HttpResponse<String> start = browser.get(app + "/oauth2/authorization/keycloak");
    Map<String, String> request =
        UriComponentsBuilder.fromUriString(Browser.location(start))
            .build()
            .getQueryParams()
            .toSingleValueMap();
    idToken = sign(idTokenClaims(request.get("nonce")), key);
    return browser.get(
        app + "/login/oauth2/code/keycloak?code=made-up-code&state=" + request.get("state"));
  }

  public String internalUrl() {
    return "http://localhost:" + server.getAddress().getPort() + "/realms/sports-news";
  }

  @Override
  public void close() {
    server.stop(0);
  }

  static RSAKey newKey() {
    try {
      return new RSAKeyGenerator(2048).keyID("test-key").generate();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  static JWTClaimsSet.Builder idTokenClaims(String nonce) {
    return claims().audience(CLIENT).claim("azp", CLIENT).claim("nonce", nonce);
  }

  static JWTClaimsSet.Builder accessTokenClaims() {
    return claims().audience(SecurityConfiguration.API_AUDIENCE);
  }

  private static JWTClaimsSet.Builder claims() {
    Instant now = Instant.now();
    return new JWTClaimsSet.Builder()
        .issuer(ISSUER)
        .subject("made-up-id")
        .claim("preferred_username", "ana")
        .claim("name", "Ana Inventada")
        .issueTime(Date.from(now))
        .expirationTime(Date.from(now.plusSeconds(300)));
  }

  String accessToken(UnaryOperator<JWTClaimsSet.Builder> change) {
    return sign(change.apply(accessTokenClaims()), key);
  }

  static String sign(JWTClaimsSet.Builder claims, RSAKey key) {
    JWSHeader header =
        new JWSHeader.Builder(JWSAlgorithm.RS256)
            .type(JOSEObjectType.JWT)
            .keyID(key.getKeyID())
            .build();
    SignedJWT token = new SignedJWT(header, claims.build());
    try {
      token.sign(new RSASSASigner(key));
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
    return token.serialize();
  }

  private void answer(HttpExchange exchange, String json) throws IOException {
    requests.incrementAndGet();
    byte[] body = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, body.length);
    exchange.getResponseBody().write(body);
    exchange.close();
  }
}
