package pt.sportsnews.backend.store;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.SocketOptions.KeepAliveOptions;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.Delay;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.ClientResourcesBuilderCustomizer;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({StorageProperties.class, LinkProperties.class})
class StoreConfiguration {

  private static final Logger LOG = LoggerFactory.getLogger(StoreConfiguration.class);
  private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(1);
  private static final Duration REDIS_RETRY = Duration.ofSeconds(5);
  private static final Duration STORAGE_TIMEOUT = Duration.ofSeconds(5);

  /** The default waits up to 30 seconds between two tries. */
  @Bean
  ClientResourcesBuilderCustomizer reconnectSoon() {
    return resources -> resources.reconnectDelay(Delay.constant(REDIS_RETRY));
  }

  /** Primary, because the sessions have a second connection factory. */
  @Bean
  @Primary
  LettuceConnectionFactory newsRedisConnectionFactory(
      DataRedisConnectionDetails details, ClientResources resources) {
    if (details.getStandalone() == null || details.getSslBundle() != null) {
      throw new IllegalStateException("Only one Redis server without TLS is supported");
    }
    var server =
        new RedisStandaloneConfiguration(
            details.getStandalone().getHost(), details.getStandalone().getPort());
    server.setDatabase(details.getStandalone().getDatabase());
    server.setUsername(details.getUsername());
    server.setPassword(details.getPassword());
    var options =
        ClientOptions.builder()
            // While the connection is lost, fail at once and don't wait for the timeout.
            .disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS)
            .socketOptions(
                SocketOptions.builder()
                    .connectTimeout(REDIS_TIMEOUT)
                    // The subscription sends nothing, so only this finds a dead connection.
                    .keepAlive(
                        KeepAliveOptions.builder()
                            .enable()
                            .idle(Duration.ofSeconds(15))
                            .interval(Duration.ofSeconds(5))
                            .count(3)
                            .build())
                    .build())
            .build();
    return new LettuceConnectionFactory(
        server,
        LettuceClientConfiguration.builder()
            .clientResources(resources)
            .clientOptions(options)
            .commandTimeout(REDIS_TIMEOUT)
            .build());
  }

  @Bean
  S3Client s3Client(StorageProperties storage) {
    return S3Client.builder()
        .endpointOverride(storage.endpoint())
        .region(Region.of(storage.region()))
        .credentialsProvider(credentials(storage))
        .forcePathStyle(true)
        .httpClientBuilder(
            UrlConnectionHttpClient.builder()
                .connectionTimeout(Duration.ofSeconds(2))
                .socketTimeout(STORAGE_TIMEOUT))
        .overrideConfiguration(config -> config.apiCallTimeout(STORAGE_TIMEOUT))
        .build();
  }

  private static AwsCredentialsProvider credentials(StorageProperties storage) {
    if (storage.accessKey().isBlank() || storage.secretKey().isBlank()) {
      LOG.warn(
          "STORAGE_ACCESS_KEY or STORAGE_SECRET_KEY is empty, so the storage is not signed in");
      return AnonymousCredentialsProvider.create();
    }
    return StaticCredentialsProvider.create(
        AwsBasicCredentials.create(storage.accessKey(), storage.secretKey()));
  }

  @Bean
  FallbackNewsReader newsReader(
      RedisConnectionFactory connections,
      JdbcClient jdbc,
      S3Client s3,
      StorageProperties storage,
      LinkProperties linkProperties,
      Clock clock) {
    var links = new Links(linkProperties.allowedHosts());
    var texts =
        new TextStorage(s3, storage.bucket(), Math.toIntExact(storage.maxObjectSize().toBytes()));
    return new FallbackNewsReader(
        new RedisNews(connections, links), new DatabaseNews(jdbc, texts, links), clock);
  }

  @Bean(initMethod = "start", destroyMethod = "close")
  RedisLiveNews liveNews(RedisConnectionFactory connections, FallbackNewsReader news) {
    return new RedisLiveNews(connections, news::summary, REDIS_RETRY);
  }
}
