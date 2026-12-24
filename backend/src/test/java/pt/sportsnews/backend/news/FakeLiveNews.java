package pt.sportsnews.backend.news;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Live news for tests: {@link #send} gives an event to every listener at once. */
public class FakeLiveNews implements LiveNews {

  /** When set, nobody can subscribe. */
  public volatile RuntimeException failure;

  private final List<Consumer<Event>> listeners = new CopyOnWriteArrayList<>();

  @Override
  public Subscription subscribe(Consumer<Event> listener) {
    if (failure != null) {
      throw failure;
    }
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  public void send(Event event) {
    listeners.forEach(listener -> listener.accept(event));
  }

  public int listeners() {
    return listeners.size();
  }
}
