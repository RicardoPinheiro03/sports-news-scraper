package pt.sportsnews.backend.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenDecoderFactory;
import org.springframework.security.oauth2.client.oidc.authentication.OidcIdTokenValidator;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.converter.ClaimTypeConverter;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.CompositeLogoutHandler;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfLogoutHandler;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.web.client.RestClient;

/**
 * Who can use which address. There are three sets of rules: the health page on its own port, apps
 * with a token, and browsers with a session cookie.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

  static final String API_AUDIENCE = "sports-news-api";

  private static final String REGISTRATION_ID = "keycloak";
  private static final String CALLBACK = "/login/oauth2/code/" + REGISTRATION_ID;

  /**
   * The addresses that open when no sign-in is required. The live stream is not one of them: its
   * limit counts the streams of each user, and all strangers would share one.
   */
  private static final String[] NEWS = {
    "/api/v1/articles",
    "/api/v1/articles/{id:\\d+}",
    "/api/v1/clubs",
    "/api/v1/leagues",
    "/api/v1/websites"
  };

  private static final Duration KEYCLOAK_TIMEOUT = Duration.ofSeconds(5);

  /** This matches only on the management port. On the main port, it never matches. */
  @Bean
  @Order(1)
  SecurityFilterChain healthChain(HttpSecurity http) throws Exception {
    return http.securityMatcher(EndpointRequest.to(HealthEndpoint.class))
        .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
        .csrf(AbstractHttpConfigurer::disable)
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .build();
  }

  /** Never reads the session cookie, so a token can't be used to avoid the CSRF check. */
  @Bean
  @Order(2)
  SecurityFilterChain appChain(HttpSecurity http, JwtDecoder accessTokens) throws Exception {
    AuthenticationEntryPoint signInRequired =
        (request, response, e) -> {
          response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
          Problems.signInRequired(response);
        };
    // The only address with "access denied" is the sign-out, which needs a session.
    AccessDeniedHandler noSession =
        (request, response, e) -> signInRequired.commence(request, response, null);
    return http.securityMatcher(SecurityConfiguration::hasBearerHeader)
        .authorizeHttpRequests(requests ->
            requests
                .requestMatchers(AccountController.SIGN_OUT)
                .denyAll()
                .anyRequest()
                .authenticated())
        .oauth2ResourceServer(server ->
            server
                .jwt(jwt -> jwt.decoder(accessTokens))
                .authenticationEntryPoint(signInRequired)
                .accessDeniedHandler(noSession))
        .exceptionHandling(errors ->
            errors.authenticationEntryPoint(signInRequired).accessDeniedHandler(noSession))
        .csrf(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(
            session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .headers(SecurityConfiguration::apiHeaders)
        .build();
  }

  @Bean
  @Order(3)
  SecurityFilterChain browserChain(
      HttpSecurity http, SecurityProperties properties, CsrfTokenRepository csrfTokens, Clock clock)
      throws Exception {
    AuthorizationManager<RequestAuthorizationContext> signedIn =
        (authentication, context) ->
            new AuthorizationDecision(
                isSignedIn(authentication.get(), properties.session().maxAge(), clock));
    AccessDeniedHandler denied =
        (request, response, e) -> {
          Authentication user = SecurityContextHolder.getContext().getAuthentication();
          if (isSignedIn(user, properties.session().maxAge(), clock)) {
            Problems.wrongCsrfToken(response);
          } else {
            Problems.signInRequired(response);
          }
        };
    return http.authorizeHttpRequests(
            requests -> {
              if (!properties.signInRequired()) {
                requests.requestMatchers(HttpMethod.GET, NEWS).permitAll();
              }
              requests.anyRequest().access(signedIn);
            })
        .oauth2Login(login ->
            login
                .redirectionEndpoint(callback -> callback.baseUri(CALLBACK))
                .successHandler(goToApp(properties.session().idleTimeout()))
                .failureHandler((request, response, e) -> response.sendRedirect("/?signin=failed")))
        .exceptionHandling(errors ->
            errors
                .authenticationEntryPoint(
                    (request, response, e) -> Problems.signInRequired(response))
                .accessDeniedHandler(denied))
        .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokens))
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .headers(SecurityConfiguration::apiHeaders)
        .build();
  }

  private static boolean hasBearerHeader(HttpServletRequest request) {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    return header != null && header.regionMatches(true, 0, "Bearer", 0, "Bearer".length());
  }

  private static boolean isSignedIn(Authentication authentication, Duration maxAge, Clock clock) {
    return authentication != null
        && authentication.getPrincipal() instanceof OidcUser user
        && user.getIdToken().getIssuedAt().plus(maxAge).isAfter(clock.instant());
  }

  private static AuthenticationSuccessHandler goToApp(Duration idleTimeout) {
    AuthenticationSuccessHandler redirect = new SimpleUrlAuthenticationSuccessHandler("/");
    return (request, response, authentication) -> {
      request.getSession().setMaxInactiveInterval(Math.toIntExact(idleTimeout.toSeconds()));
      redirect.onAuthenticationSuccess(request, response, authentication);
    };
  }

  private static void apiHeaders(HeadersConfigurer<HttpSecurity> headers) {
    headers
        .contentSecurityPolicy(
            csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
        .httpStrictTransportSecurity(hsts -> hsts.requestMatcher(AnyRequestMatcher.INSTANCE));
  }

  @Bean
  CsrfTokenRepository csrfTokens() {
    CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
    repository.setCookieCustomizer(cookie -> cookie.secure(true).sameSite("Lax").path("/"));
    return repository;
  }

  @Bean
  LogoutHandler endSession(CsrfTokenRepository csrfTokens) {
    return new CompositeLogoutHandler(
        List.of(new SecurityContextLogoutHandler(), new CsrfLogoutHandler(csrfTokens)));
  }

  /**
   * The addresses are built here and not read from Keycloak, so that the backend can start when
   * Keycloak is down.
   */
  @Bean
  ClientRegistrationRepository keycloakClient(SecurityProperties properties) {
    SecurityProperties.Keycloak keycloak = properties.keycloak();
    return new InMemoryClientRegistrationRepository(
        ClientRegistration.withRegistrationId(REGISTRATION_ID)
            .clientId(keycloak.clientId())
            .clientSecret(keycloak.clientSecret())
            .clientSettings(
                ClientRegistration.ClientSettings.builder().requireProofKey(true).build())
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri(properties.url() + CALLBACK)
            .scope("openid", "profile")
            .issuerUri(keycloak.issuer())
            .authorizationUri(keycloak.issuer() + "/protocol/openid-connect/auth")
            .tokenUri(keycloak.internalUrl() + "/protocol/openid-connect/token")
            .jwkSetUri(keysAddress(keycloak))
            .build());
  }

  /** Forgets the access token and the refresh token at once, because the backend needs neither. */
  @Bean
  OAuth2AuthorizedClientRepository noStoredTokens() {
    return new OAuth2AuthorizedClientRepository() {
      @Override
      public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
          String id, Authentication principal, HttpServletRequest request) {
        return null;
      }

      @Override
      public void saveAuthorizedClient(
          OAuth2AuthorizedClient client,
          Authentication principal,
          HttpServletRequest request,
          HttpServletResponse response) {}

      @Override
      public void removeAuthorizedClient(
          String id,
          Authentication principal,
          HttpServletRequest request,
          HttpServletResponse response) {}
    };
  }

  /** Like the default of Spring Security, but with a time limit. */
  @Bean
  OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenClient() {
    var client = new RestClientAuthorizationCodeTokenResponseClient();
    client.setRestClient(
        RestClient.builder()
            .requestFactory(keycloakRequests())
            .configureMessageConverters(converters ->
                converters
                    .addCustomConverter(new FormHttpMessageConverter())
                    .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
            .build());
    return client;
  }

  /** Checks the ID token like the default of Spring Security, but with a time limit. */
  @Bean
  JwtDecoderFactory<ClientRegistration> idTokens(ClientRegistrationRepository clients) {
    ClientRegistration client = clients.findByRegistrationId(REGISTRATION_ID);
    NimbusJwtDecoder decoder = decoder(client.getProviderDetails().getJwkSetUri());
    decoder.setJwtValidator(
        JwtValidators.createDefaultWithValidators(List.of(new OidcIdTokenValidator(client))));
    decoder.setClaimSetConverter(
        new ClaimTypeConverter(OidcIdTokenDecoderFactory.createDefaultClaimTypeConverters()));
    return registration -> decoder;
  }

  // Spring Security still needs a RestTemplate here, and has no way to give it a RestClient.
  @SuppressWarnings("removal")
  private static NimbusJwtDecoder decoder(String keysAddress) {
    return NimbusJwtDecoder.withJwkSetUri(keysAddress)
        .jwsAlgorithm(SignatureAlgorithm.RS256)
        .restOperations(new org.springframework.web.client.RestTemplate(keycloakRequests()))
        .build();
  }

  private static ClientHttpRequestFactory keycloakRequests() {
    var requests =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(KEYCLOAK_TIMEOUT)
                .build());
    requests.setReadTimeout(KEYCLOAK_TIMEOUT);
    return requests;
  }

  @Bean
  JwtDecoder accessTokens(SecurityProperties properties) {
    JwtTimestampValidator times = new JwtTimestampValidator();
    times.setAllowEmptyExpiryClaim(false);
    NimbusJwtDecoder decoder = decoder(keysAddress(properties.keycloak()));
    decoder.setJwtValidator(
        JwtValidators.createDefaultWithValidators(
            List.of(
                new JwtIssuerValidator(properties.keycloak().issuer()),
                new JwtAudienceValidator(API_AUDIENCE),
                times)));
    return decoder;
  }

  private static String keysAddress(SecurityProperties.Keycloak keycloak) {
    return keycloak.internalUrl() + "/protocol/openid-connect/certs";
  }
}
