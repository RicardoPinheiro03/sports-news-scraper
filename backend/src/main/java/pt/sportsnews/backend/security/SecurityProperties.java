package pt.sportsnews.backend.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;

/**
 * The settings for sign-in and sessions.
 *
 * @param url the address of the app in the browser
 * @param signInRequired false opens the news to everybody. The account and the live stream still
 *     need a sign-in. It is not a {@code boolean}, because then an empty value would mean false.
 */
@Validated
@ConfigurationProperties("app")
record SecurityProperties(
    @Pattern(regexp = ADDRESS, message = ADDRESS_MESSAGE) String url,
    @NotNull Boolean signInRequired,
    @Valid @NotNull Keycloak keycloak,
    @Valid @NotNull Session session,
    @Valid @NotNull SessionRedis sessionRedis) {

  private static final String ADDRESS = "https?://\\S*[^/\\s]";
  private static final String ADDRESS_MESSAGE =
      "must start with http:// or https://, and must not end with /";

  /**
   * @param issuer the public address of the realm, as in the tokens
   * @param internalUrl the address of the realm for requests from the backend
   */
  record Keycloak(
      @Pattern(regexp = ADDRESS, message = ADDRESS_MESSAGE) String issuer,
      @Pattern(regexp = ADDRESS, message = ADDRESS_MESSAGE) String internalUrl,
      @NotBlank String clientId,
      @NotBlank String clientSecret) {

    Keycloak {
      internalUrl = StringUtils.hasText(internalUrl) ? internalUrl : issuer;
    }
  }

  /**
   * @param idleTimeout a session ends after this time without a request
   * @param maxAge a session always ends after this time
   */
  record Session(@NotNull Duration idleTimeout, @NotNull Duration maxAge) {}

  record SessionRedis(
      @NotBlank String host, @Min(1) @Max(65535) int port, @NotBlank String password) {}
}
