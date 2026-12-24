package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import pt.sportsnews.backend.news.LiveNews.Event;
import tools.jackson.databind.json.JsonMapper;

@Timeout(20)
class LiveStreamTest {

  private final MovableClock clock = new MovableClock();
  private volatile boolean signedIn = true;

  private LiveStream stream(Duration heartbeat, int queueSize) {
    var settings = new LiveSettings(heartbeat, Duration.ofMinutes(30), 1, 1, queueSize);
    return new LiveStream("ana", () -> signedIn, settings, clock, new JsonMapper());
  }

  @Test
  void sendsHeartbeatsAndEndsAfterTheLongestTime() throws Exception {
    var text = new StringBuilder();
    var out =
        new OutputStream() {
          @Override
          public void write(int b) {
            text.append((char) b);
          }

          @Override
          public void flush() {
            // Each write takes ten minutes, so there is time for "ready" and two heartbeats.
            clock.move(Duration.ofMinutes(10));
          }
        };

    stream(Duration.ofMillis(1), 1).writeTo(out);

    assertThat(text).hasToString("event: ready\ndata: {}\n\n:\n\n:\n\n");
  }

  @Test
  void disconnectsASlowClientInsteadOfKeepingItsEvents() throws Exception {
    var stream = stream(Duration.ofSeconds(20), 3);
    var writing = new CountDownLatch(1);
    var clientReads = new CountDownLatch(1);
    var written = new AtomicInteger();
    var out =
        new OutputStream() {
          @Override
          public void write(int b) {
            written.incrementAndGet();
          }

          @Override
          public void flush() {
            writing.countDown();
            try {
              clientReads.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };
    Thread writer =
        Thread.ofVirtual()
            .start(() -> {
              try {
                stream.writeTo(out);
              } catch (Exception e) {
                throw new AssertionError(e);
              }
            });
    writing.await();

    // This thread never waits for the client.
    for (int id = 1; id <= 1000; id++) {
      stream.add(new Event.Removed(id));
    }
    clientReads.countDown();
    writer.join();

    assertThat(written).hasValue("event: ready\ndata: {}\n\n".length());
  }

  @Test
  void keepsAsManyEventsAsAllowed() throws Exception {
    var stream = stream(Duration.ofSeconds(20), 3);
    var out = new ByteArrayOutputStream();
    for (int id = 1; id <= 3; id++) {
      stream.add(new Event.Removed(id));
    }
    Thread ender =
        Thread.ofVirtual()
            .start(() -> {
              while (!out.toString(StandardCharsets.UTF_8).contains("{\"id\":3}")) {
                Thread.onSpinWait();
                Thread.yield();
              }
              stream.end();
            });

    stream.writeTo(out);
    ender.join();

    assertThat(out.toString(StandardCharsets.UTF_8)).contains("{\"id\":1}", "{\"id\":2}");
  }

  @Test
  void endsWithoutTheWaitingEventsAfterTheSignOut() throws Exception {
    LiveStream stream = stream(Duration.ofMillis(1), 1);
    stream.add(new Event.Removed(1));
    signedIn = false;
    var out = new ByteArrayOutputStream();

    stream.writeTo(out);

    assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("event: ready\ndata: {}\n\n");
  }
}
