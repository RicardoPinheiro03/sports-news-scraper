package pt.sportsnews.backend.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.security.Principal;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.session.SessionRepository;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import pt.sportsnews.backend.news.LiveNews;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends live events. Each stream keeps its request thread, which costs little because it is a
 * virtual thread.
 *
 * <p>As a {@link SmartLifecycle} in the default phase it stops before the web server, which would
 * otherwise wait for the open streams.
 */
@RestController
class LiveController implements SmartLifecycle {

  private static final Logger log = LoggerFactory.getLogger(LiveController.class);

  private final LiveNews news;
  private final LiveSettings settings;
  private final Clock clock;
  private final JsonMapper json;
  private final ObjectProvider<SessionRepository<?>> sessions;

  // Both are guarded by "streams".
  private final Set<LiveStream> streams = new HashSet<>();
  private boolean running;

  LiveController(
      LiveNews news,
      LiveSettings settings,
      Clock clock,
      JsonMapper json,
      ObjectProvider<SessionRepository<?>> sessions) {
    this.news = news;
    this.settings = settings;
    this.clock = clock;
    this.json = json;
    this.sessions = sessions;
  }

  @GetMapping("/api/v1/articles/live")
  void live(
      HttpMethod method,
      Principal principal,
      HttpServletRequest request,
      HttpServletResponse response)
      throws HttpRequestMethodNotSupportedException {
    // Spring also sends HEAD here, and that answer would stay open without any content.
    if (method != HttpMethod.GET) {
      throw new HttpRequestMethodNotSupportedException(method.name(), List.of("GET"));
    }
    HttpSession session = request.getSession(false);
    String sessionId = session == null ? null : session.getId();
    var stream =
        new LiveStream(
            principal == null ? "" : principal.getName(),
            () -> hasSession(sessionId),
            settings,
            clock,
            json);
    open(stream);
    try {
      // Subscribe before "ready", so that no event is lost between the two.
      LiveNews.Subscription subscription = news.subscribe(stream::add);
      try {
        send(stream, response);
      } finally {
        subscription.close();
      }
    } finally {
      synchronized (streams) {
        streams.remove(stream);
      }
    }
  }

  /** False after a sign-out, also when another copy of the backend did it. */
  private boolean hasSession(String id) {
    SessionRepository<?> repository = sessions.getIfAvailable();
    if (id == null || repository == null) {
      // An app with a token has no session.
      return true;
    }
    try {
      return repository.findById(id) != null;
    } catch (DataAccessException e) {
      log.warn("A live stream goes on, because the sessions can't be read");
      return true;
    }
  }

  private static void send(LiveStream stream, HttpServletResponse response) {
    response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
    // Both stop a proxy from keeping the events back.
    response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    response.setHeader("X-Accel-Buffering", "no");
    try {
      stream.writeTo(response.getOutputStream());
    } catch (IOException e) {
      log.debug("The client of a live stream is gone", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private void open(LiveStream stream) {
    synchronized (streams) {
      if (!running) {
        throw unavailable("The server is stopping. Try again later.");
      }
      if (streams.size() >= settings.maxStreams()) {
        log.warn("The limit of {} live streams is reached", settings.maxStreams());
        throw unavailable("Too many live streams are open. Try again later.");
      }
      long ofUser = streams.stream().filter(s -> s.user().equals(stream.user())).count();
      if (ofUser >= settings.maxStreamsPerUser()) {
        throw unavailable("You have too many live streams open. Close one, or try again later.");
      }
      streams.add(stream);
    }
  }

  private static ApiException unavailable(String detail) {
    return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, detail);
  }

  @Override
  public void start() {
    synchronized (streams) {
      running = true;
    }
  }

  @Override
  public void stop() {
    synchronized (streams) {
      running = false;
      streams.forEach(LiveStream::end);
    }
  }

  @Override
  public boolean isRunning() {
    synchronized (streams) {
      return running;
    }
  }
}
