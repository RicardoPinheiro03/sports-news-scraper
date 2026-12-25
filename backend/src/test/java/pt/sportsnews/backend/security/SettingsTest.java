package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.session.data.redis.RedisSessionRepository;

/** The settings from the environment, with the real {@code application.yaml}. */
class SettingsTest {

  private static final String[] ENVIRONMENT = {
    "APP_URL=https://news.invalid",
    "KEYCLOAK_ISSUER=https://sign-in.invalid/realms/sports-news",
    "KEYCLOAK_CLIENT_SECRET=made-up-secret",
    "SESSION_REDIS_HOST=session-redis.invalid",
    "SESSION_REDIS_PASSWORD=made-up-password"
  };

  private final WebApplicationContextRunner app =
      new WebApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(TestApp.class);

  /** Like the Redis of the news, which another part of the backend defines. */
  static class News {
    @Bean
    @Primary
    RedisConnectionFactory newsRedis() {
      return new LettuceConnectionFactory(new RedisStandaloneConfiguration("news.invalid", 6379));
    }

    @Bean
    Consumer consumer(@Autowired RedisConnectionFactory redis) {
      return new Consumer(redis);
    }
  }

  record Consumer(RedisConnectionFactory redis) {}

  @Test
  void readsTheEnvironment() {
    app.withPropertyValues(ENVIRONMENT)
        .run(context -> {
          SecurityProperties settings = context.getBean(SecurityProperties.class);
          assertThat(settings.url()).isEqualTo("https://news.invalid");
          assertThat(settings.signInRequired()).isTrue();
          assertThat(settings.keycloak().internalUrl())
              .isEqualTo("https://sign-in.invalid/realms/sports-news");
          assertThat(settings.keycloak().clientId()).isEqualTo("sports-news-pwa");
          assertThat(settings.sessionRedis().port()).isEqualTo(6379);
        });
  }

  @Test
  void opensTheNewsOnlyWhenTheSettingSaysSo() {
    app.withPropertyValues(ENVIRONMENT)
        .withPropertyValues("SIGN_IN_REQUIRED=false")
        .run(context ->
            assertThat(context.getBean(SecurityProperties.class).signInRequired()).isFalse());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "fals"})
  void neverTakesAWrongValueAsAnOpenApp(String value) {
    app.withPropertyValues(ENVIRONMENT)
        .withPropertyValues("SIGN_IN_REQUIRED=" + value)
        .run(context -> assertThat(context).hasFailed());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "APP_URL",
        "KEYCLOAK_ISSUER",
        "KEYCLOAK_CLIENT_SECRET",
        "SESSION_REDIS_HOST",
        "SESSION_REDIS_PASSWORD"
      })
  void doesNotStartWithoutARequiredSetting(String missing) {
    app.withPropertyValues(
            Arrays.stream(ENVIRONMENT)
                .filter(setting -> !setting.startsWith(missing + "="))
                .toArray(String[]::new))
        .run(SettingsTest::assertRefusesTheSettings);
  }

  @ParameterizedTest
  @CsvSource({
    "APP_URL, https://news.invalid/",
    "APP_URL, news.invalid",
    "KEYCLOAK_ISSUER, https://sign-in.invalid/realms/sports-news/",
    "KEYCLOAK_INTERNAL_URL, keycloak:8080",
    "SESSION_REDIS_PORT, 0"
  })
  void doesNotStartWithAWrongSetting(String name, String value) {
    app.withPropertyValues(ENVIRONMENT)
        .withPropertyValues(name + "=" + value)
        .run(SettingsTest::assertRefusesTheSettings);
  }

  private static void assertRefusesTheSettings(AssertableWebApplicationContext context) {
    assertThat(context)
        .getFailure()
        .hasRootCauseInstanceOf(BindValidationException.class)
        .hasStackTraceContaining("'app'");
  }

  @Test
  void sessionsNeverUseTheRedisOfTheNews() {
    app.withPropertyValues(ENVIRONMENT)
        .withUserConfiguration(News.class)
        .run(context -> {
          RedisSessionRepository sessions = context.getBean(RedisSessionRepository.class);
          RedisTemplate<?, ?> redis = (RedisTemplate<?, ?>) sessions.getSessionRedisOperations();
          assertThat(host(redis.getConnectionFactory())).isEqualTo("session-redis.invalid");
          assertThat(host(context.getBean(Consumer.class).redis())).isEqualTo("news.invalid");
        });
  }

  private static String host(RedisConnectionFactory factory) {
    return ((LettuceConnectionFactory) factory).getHostName();
  }
}
