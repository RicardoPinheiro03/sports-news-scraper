package pt.sportsnews.backend.web;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import pt.sportsnews.backend.news.LiveNews.Event;
import pt.sportsnews.backend.web.ApiModel.RemovedJson;
import pt.sportsnews.backend.web.ApiModel.SummaryJson;
import tools.jackson.databind.json.JsonMapper;

/**
 * The live events of one client. Other threads add events, and the request's thread writes them.
 */
class LiveStream {

  private final String user;
  private final BooleanSupplier signedIn;
  private final LiveSettings settings;
  private final Clock clock;
  private final JsonMapper json;
  private final BlockingQueue<Event> queue;
  private volatile boolean ended;

  LiveStream(
      String user, BooleanSupplier signedIn, LiveSettings settings, Clock clock, JsonMapper json) {
    this.user = user;
    this.signedIn = signedIn;
    this.settings = settings;
    this.clock = clock;
    this.json = json;
    this.queue = new ArrayBlockingQueue<>(settings.queueSize());
  }

  String user() {
    return user;
  }

  /** Never waits. A client that is too slow is disconnected. */
  void add(Event event) {
    if (!ended && !queue.offer(event)) {
      end();
    }
  }

  void end() {
    ended = true;
    queue.clear();
    // Any event wakes the writer. It is not sent.
    queue.offer(new Event.Reset());
  }

  /**
   * Write events until the stream ends or the user is no longer signed in. An {@link IOException}
   * means that the client is gone.
   */
  void writeTo(OutputStream out) throws IOException, InterruptedException {
    Instant end = clock.instant().plus(settings.maxDuration());
    write(out, "ready", Map.of());
    while (true) {
      Duration left = Duration.between(clock.instant(), end);
      if (!left.isPositive()) {
        return;
      }
      Duration wait = left.compareTo(settings.heartbeat()) < 0 ? left : settings.heartbeat();
      Event event = queue.poll(wait.toNanos(), TimeUnit.NANOSECONDS);
      if (ended || !signedIn.getAsBoolean()) {
        return;
      }
      switch (event) {
        case null -> write(out, ":\n\n");
        case Event.New(var article) -> write(out, "new", SummaryJson.of(article));
        case Event.Changed(var article) -> write(out, "changed", SummaryJson.of(article));
        case Event.Removed(long id) -> write(out, "removed", new RemovedJson(id));
        case Event.Reset() -> write(out, "ready", Map.of());
      }
    }
  }

  private void write(OutputStream out, String name, Object data) throws IOException {
    // JSON has no line breaks here, so the data is always one line.
    write(out, "event: " + name + "\ndata: " + json.writeValueAsString(data) + "\n\n");
  }

  private static void write(OutputStream out, String text) throws IOException {
    out.write(text.getBytes(StandardCharsets.UTF_8));
    out.flush();
  }
}
