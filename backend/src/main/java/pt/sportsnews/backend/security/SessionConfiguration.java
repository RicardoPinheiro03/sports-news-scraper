package pt.sportsnews.backend.security;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import io.lettuce.core.SocketOptions;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.session.data.redis.config.annotation.SpringSessionRedisConnectionFactory;

@Configuration(proxyBeanMethods = false)
class SessionConfiguration {

  private static final Duration TIMEOUT = Duration.ofSeconds(2);

  /**
   * The Redis for the sessions. Spring Session uses this one because of the qualifier. All other
   * code can't get it by accident, because it is not a default candidate.
   */
  @Bean(defaultCandidate = false)
  @SpringSessionRedisConnectionFactory
  RedisConnectionFactory sessionRedisConnectionFactory(SecurityProperties properties) {
    SecurityProperties.SessionRedis redis = properties.sessionRedis();
    RedisStandaloneConfiguration server =
        new RedisStandaloneConfiguration(redis.host(), redis.port());
    server.setPassword(redis.password());
    // Fail fast when Redis is down, so that the answer is a quick 503.
    ClientOptions options =
        ClientOptions.builder()
            .disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS)
            .socketOptions(SocketOptions.builder().connectTimeout(TIMEOUT).build())
            .build();
    return new LettuceConnectionFactory(
        server,
        LettuceClientConfiguration.builder()
            .commandTimeout(TIMEOUT)
            .clientOptions(options)
            .build());
  }
}
