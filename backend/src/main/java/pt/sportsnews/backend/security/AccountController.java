package pt.sportsnews.backend.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.URI;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.ClaimAccessor;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

@RestController
class AccountController {

  static final String SIGN_OUT = "/api/v1/sign-out";

  record Me(String name) {}

  record SignedOut(URI redirectTo) {}

  private final SecurityProperties properties;
  private final LogoutHandler endSession;

  AccountController(SecurityProperties properties, LogoutHandler endSession) {
    this.properties = properties;
    this.endSession = endSession;
  }

  @GetMapping("/api/v1/me")
  Me me(@AuthenticationPrincipal ClaimAccessor user) {
    return new Me(
        Stream.of("name", "preferred_username", "sub")
            .map(user::getClaimAsString)
            .filter(StringUtils::hasText)
            .findFirst()
            .orElseThrow());
  }

  @PostMapping(SIGN_OUT)
  SignedOut signOut(
      @AuthenticationPrincipal OidcUser user,
      Authentication authentication,
      HttpServletRequest request,
      HttpServletResponse response) {
    endSession.logout(request, response, authentication);
    return new SignedOut(
        UriComponentsBuilder.fromUriString(properties.keycloak().issuer())
            .path("/protocol/openid-connect/logout")
            .queryParam("id_token_hint", "{idToken}")
            .queryParam("post_logout_redirect_uri", "{app}")
            .encode()
            .buildAndExpand(
                Map.of("idToken", user.getIdToken().getTokenValue(), "app", properties.url() + "/"))
            .toUri());
  }
}
