package pt.sportsnews.backend.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static pt.sportsnews.backend.store.TestArticle.article;
import static pt.sportsnews.backend.store.TestStores.MIDDLEWARE;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.LiveNews.Event;
import pt.sportsnews.backend.news.LiveNews.Subscription;
import pt.sportsnews.backend.news.NewsUnavailableException;

class RedisLiveNewsTest {

  private static final Event RESET = new Event.Reset();

  private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
  private final Map<Long, ArticleSummary> articles = new ConcurrentHashMap<>();
  private TestProxy proxy;
  private LettuceConnectionFactory connections;
  private RedisLiveNews news;

  @BeforeEach
  void create() {
    TestStores.clear();
    articles.put(1L, article(1, 1).summary());
    proxy = new TestProxy(TestStores.redisPort());
    connections = TestStores.redis(proxy.port());
    news = new RedisLiveNews(connections, this::load, Duration.ofMillis(100));
  }

  @AfterEach
  void stop() throws Exception {
    news.close();
    connections.destroy();
    proxy.close();
  }

  private Optional<ArticleSummary> load(long id) {
    if (id == 500) {
      throw new NewsUnavailableException("down", null);
    }
    return Optional.ofNullable(articles.get(id));
  }

  /** The first event is the reset of the new subscription. */
  private void connect() throws Exception {
    proxy.start();
    news.subscribe(events::add);
    news.start();
    assertThat(next()).isEqualTo(RESET);
  }

  private Event next() throws InterruptedException {
    return events.poll(10, TimeUnit.SECONDS);
  }

  private static void send(String message) {
    MIDDLEWARE.convertAndSend(RedisLiveNews.CHANNEL, message);
  }

  @Test
  void passesOnAllTypesInOrder() throws Exception {
    connect();
    send("{\"type\":\"new\",\"id\":1}");
    send("{\"type\":\"changed\",\"id\":1}");
    send("{\"type\":\"removed\",\"id\":7}");
    send("{\"type\":\"reset\"}");

    assertThat(next()).isEqualTo(new Event.New(article(1, 1).summary()));
    assertThat(next()).isEqualTo(new Event.Changed(article(1, 1).summary()));
    assertThat(next()).isEqualTo(new Event.Removed(7));
    assertThat(next()).isEqualTo(RESET);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "x",
        "[]",
        "null",
        "{}",
        "{\"type\":null}",
        "{\"type\":5}",
        "{\"type\":\"other\",\"id\":1}",
        "{\"type\":\"new\"}",
        "{\"type\":\"new\",\"id\":\"1\"}",
        "{\"type\":\"removed\",\"id\":null}",
        "{\"type\":\"new\",\"id\":404}"
      })
  void ignoresMessagesThatSayNothingUseful(String message) throws Exception {
    connect();
    send(message);
    send("{\"type\":\"removed\",\"id\":7}");

    assertThat(next()).isEqualTo(new Event.Removed(7));
  }

  @Test
  void sendsAResetWhenTheArticleCanNotBeLoaded() throws Exception {
    connect();
    send("{\"type\":\"new\",\"id\":500}");

    assertThat(next()).isEqualTo(RESET);
  }

  @Test
  void aBrokenOrSlowListenerDoesNotStopTheOthers() throws Exception {
    var never = new CountDownLatch(1);
    news.subscribe(event -> {
      throw new IllegalStateException("broken listener");
    });
    news.subscribe(event -> {
      try {
        never.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    });
    connect();
    for (int id = 0; id < 300; id++) {
      send("{\"type\":\"removed\",\"id\":" + id + "}");
      assertThat(next()).isEqualTo(new Event.Removed(id));
    }
    never.countDown();
  }

  @Test
  void allListenersShareOneSubscriptionInRedis() throws Exception {
    connect();
    news.subscribe(event -> {});

    assertThat(subscriptionsInRedis()).isEqualTo(1);
  }

  private static long subscriptionsInRedis() {
    return MIDDLEWARE.execute(
        (RedisCallback<Long>)
            connection ->
                connection.serverCommands().getClientList().stream()
                    .filter(client -> "1".equals(client.get("sub")))
                    .count());
  }

  @Test
  void aClosedSubscriptionGetsNothingMore() throws Exception {
    connect();
    BlockingQueue<Event> others = new LinkedBlockingQueue<>();
    Subscription subscription = news.subscribe(others::add);
    subscription.close();
    subscription.close();
    send("{\"type\":\"reset\"}");

    assertThat(next()).isEqualTo(RESET);
    assertThat(others).isEmpty();
  }

  @Test
  void sendsAResetAfterTheConnectionWasLost() throws Exception {
    connect();
    proxy.stop();
    Awaitility.await().until(() -> subscriptionsInRedis() == 0);
    send("{\"type\":\"removed\",\"id\":7}");
    proxy.start();

    assertThat(next()).isEqualTo(RESET);
    send("{\"type\":\"removed\",\"id\":8}");
    assertThat(next()).isEqualTo(new Event.Removed(8));
  }

  @Test
  void startsWithoutRedisAndConnectsLater() throws Exception {
    news.subscribe(events::add);
    news.start();
    Thread.sleep(300);
    assertThat(events).isEmpty();
    proxy.start();

    assertThat(next()).isEqualTo(RESET);
    send("{\"type\":\"removed\",\"id\":8}");
    assertThat(next()).isEqualTo(new Event.Removed(8));
  }

  @Test
  void canBeClosedBeforeItHasAConnection() {
    news.start();
    assertThatCode(news::close).doesNotThrowAnyException();
  }
}
