package pt.sportsnews.backend.store;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives messages to one reader, in order and on its own thread, so that a slow or broken reader
 * stops nobody else. When it is full, one message "you missed something" replaces all that wait.
 */
final class Mailbox<T> implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(Mailbox.class);

  private final Consumer<T> reader;
  private final ThreadPoolExecutor executor;
  private volatile boolean closed;

  Mailbox(int size, T missed, Consumer<T> reader) {
    this.reader = reader;
    this.executor =
        new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(size),
            Thread.ofVirtual().name("live-news").factory(),
            (task, full) -> {
              if (!full.isShutdown()) {
                full.getQueue().clear();
                full.execute(() -> read(missed));
              }
            });
  }

  void offer(T message) {
    executor.execute(() -> read(message));
  }

  private void read(T message) {
    if (closed) {
      return;
    }
    try {
      reader.accept(message);
    } catch (RuntimeException e) {
      LOG.warn("A reader of live news failed: {}", e.getClass().getName());
    }
  }

  /** Does not interrupt the reader, because the reader itself can call this. */
  @Override
  public void close() {
    closed = true;
    executor.shutdown();
  }
}
