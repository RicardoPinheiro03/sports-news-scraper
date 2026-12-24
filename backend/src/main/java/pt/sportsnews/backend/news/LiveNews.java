package pt.sportsnews.backend.news;

import java.util.function.Consumer;

/** Tells listeners about new and changed articles, as they arrive. */
public interface LiveNews {

  sealed interface Event {

    /** An article that can be seen for the first time. */
    record New(ArticleSummary article) implements Event {}

    /** An article with a new title, text, address or club. */
    record Changed(ArticleSummary article) implements Event {}

    /** An article that is gone, because the same news is in another article. */
    record Removed(long id) implements Event {}

    /** Some events may be lost, so the list must be read again. */
    record Reset() implements Event {}
  }

  /** Call the listener for each event, until the subscription is closed. */
  Subscription subscribe(Consumer<Event> listener);

  interface Subscription extends AutoCloseable {
    @Override
    void close();
  }
}
