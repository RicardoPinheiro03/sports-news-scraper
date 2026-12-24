package pt.sportsnews.backend.web;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.security.Principal;
import java.time.Clock;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientAutoConfiguration;
import org.springframework.boot.security.oauth2.client.autoconfigure.servlet.OAuth2ClientWebSecurityAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.web.OAuth2ResourceServerWebSecurityAutoConfiguration;
import org.springframework.boot.session.autoconfigure.SessionAutoConfiguration;
import org.springframework.boot.session.data.redis.autoconfigure.SessionDataRedisAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import pt.sportsnews.backend.news.FakeLiveNews;
import pt.sportsnews.backend.news.FakeNewsReader;

/**
 * Only the web part, with made-up news and without sign-in. It has no {@code @Configuration}, so
 * that the scan of the real app never finds it.
 */
@EnableAutoConfiguration(
    exclude = {
      DataRedisAutoConfiguration.class,
      DataSourceAutoConfiguration.class,
      ManagementWebSecurityAutoConfiguration.class,
      OAuth2ClientAutoConfiguration.class,
      OAuth2ClientWebSecurityAutoConfiguration.class,
      OAuth2ResourceServerAutoConfiguration.class,
      OAuth2ResourceServerWebSecurityAutoConfiguration.class,
      SecurityFilterAutoConfiguration.class,
      ServletWebSecurityAutoConfiguration.class,
      SessionAutoConfiguration.class,
      SessionDataRedisAutoConfiguration.class,
      UserDetailsServiceAutoConfiguration.class
    })
@EnableConfigurationProperties({LeagueSettings.class, LiveSettings.class})
@Import({
  ApiErrors.class,
  ArticleRequests.class,
  KnownClubs.class,
  LiveController.class,
  NewsController.class,
  OutsideErrorController.class,
  WebConfiguration.class
})
class WebTestApp {

  static final String USER_HEADER = "X-Test-User";
  static final String BROKEN_FILTER_HEADER = "X-Test-Broken-Filter";

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  FakeNewsReader reader() {
    return new FakeNewsReader();
  }

  @Bean
  FakeLiveNews liveNews() {
    return new FakeLiveNews();
  }

  /** Stands in for the sign-in, and for a filter that fails. */
  @Bean
  Filter testFilter() {
    return (request, response, chain) -> {
      var http = (HttpServletRequest) request;
      if (http.getHeader(BROKEN_FILTER_HEADER) != null) {
        throw new IllegalStateException("SECRET in a filter");
      }
      String user = http.getHeader(USER_HEADER);
      chain.doFilter(
          user == null
              ? http
              : new HttpServletRequestWrapper(http) {
                @Override
                public Principal getUserPrincipal() {
                  return () -> user;
                }
              },
          response);
    };
  }
}
