package pt.sportsnews.backend.store;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.SubscriptionListener;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.LiveNews;
import pt.sportsnews.backend.news.NewsUnavailableException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Passes on the messages of the middleware. All listeners share one Redis subscription.
 *
 * <p>The first connection is tried here until it works. After that, Lettuce connects again by
 * itself and repeats the subscription.
 */
final class RedisLiveNews implements LiveNews, AutoCloseable {

  static final String CHANNEL = "news:v1:events";

  private static final Logger LOG = LoggerFactory.getLogger(RedisLiveNews.class);
  private static final String RESET = "{\"type\":\"reset\"}";
  private static final int WAITING_MESSAGES = 1000;
  private static final int WAITING_EVENTS = 100;

  private final RedisConnectionFactory connections;
  private final Function<Long, Optional<ArticleSummary>> articles;
  private final Duration retryDelay;
  private final JsonMapper json = JsonMapper.shared();
  private final Set<Mailbox<Event>> listeners = ConcurrentHashMap.newKeySet();
  // Articles must not be loaded on the thread of the Redis client, which would wait for itself.
  private final Mailbox<String> messages = new Mailbox<>(WAITING_MESSAGES, RESET, this::handle);
  private volatile Thread connecting;
  private volatile RedisConnection connection;

  /**
   * @param articles loads an article by its id
   */
  RedisLiveNews(
      RedisConnectionFactory connections,
      Function<Long, Optional<ArticleSummary>> articles,
      Duration retryDelay) {
    this.connections = connections;
    this.articles = articles;
    this.retryDelay = retryDelay;
  }

  void start() {
    connecting = Thread.ofVirtual().name("live-news-start").start(this::connect);
  }

  @Override
  public Subscription subscribe(Consumer<Event> listener) {
    var mailbox = new Mailbox<Event>(WAITING_EVENTS, new Event.Reset(), listener);
    listeners.add(mailbox);
    return () -> {
      listeners.remove(mailbox);
      mailbox.close();
    };
  }

  @Override
  public void close() {
    if (connecting != null) {
      connecting.interrupt();
    }
    if (connection != null) {
      connection.close();
    }
    messages.close();
    listeners.forEach(Mailbox::close);
  }

  private void connect() {
    while (true) {
      RedisConnection attempt = null;
      try {
        attempt = connections.getConnection();
        attempt.subscribe(new Receiver(), CHANNEL.getBytes(UTF_8));
        connection = attempt;
        return;
      } catch (RuntimeException e) {
        LOG.warn("No live news yet, Redis does not answer: {}", e.getClass().getSimpleName());
        if (attempt != null) {
          attempt.close();
        }
      }
      try {
        Thread.sleep(retryDelay);
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  private void handle(String message) {
    try {
      event(json.readTree(message))
          .ifPresent(event -> listeners.forEach(listener -> listener.offer(event)));
    } catch (JacksonException e) {
      LOG.warn("A live message can't be read: {}", e.getClass().getSimpleName());
    }
  }

  private Optional<Event> event(JsonNode message) {
    String type = message.required("type").stringValue();
    return switch (type) {
      case "new" -> load(message, Event.New::new);
      case "changed" -> load(message, Event.Changed::new);
      case "removed" -> Optional.of(new Event.Removed(id(message)));
      case "reset" -> Optional.of(new Event.Reset());
      case null, default -> {
        LOG.info("A live message has an unknown type");
        yield Optional.empty();
      }
    };
  }

  private Optional<Event> load(JsonNode message, Function<ArticleSummary, Event> event) {
    long id = id(message);
    try {
      return articles.apply(id).map(event);
    } catch (NewsUnavailableException e) {
      LOG.warn("Article {} of a live message can't be loaded", id);
      return Optional.of(new Event.Reset());
    }
  }

  private static long id(JsonNode message) {
    return message.required("id").longValue();
  }

  private final class Receiver implements MessageListener, SubscriptionListener {

    @Override
    public void onMessage(Message message, byte[] pattern) {
      messages.offer(new String(message.getBody(), UTF_8));
    }

    /** Also called after each new connection. Messages before it can be lost. */
    @Override
    public void onChannelSubscribed(byte[] channel, long count) {
      messages.offer(RESET);
    }
  }
}
