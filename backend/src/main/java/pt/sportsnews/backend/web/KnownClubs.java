package pt.sportsnews.backend.web;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import pt.sportsnews.backend.news.Club;
import pt.sportsnews.backend.news.NewsReader;
import pt.sportsnews.backend.news.NewsUnavailableException;

/** Knows which club ids exist. It keeps the list for a short time. */
@Component
class KnownClubs {

  static final Duration KEEP = Duration.ofMinutes(1);

  private static final Logger log = LoggerFactory.getLogger(KnownClubs.class);

  /**
   * @param ids null when the list could not be read
   */
  private record Snapshot(Set<String> ids, Instant readAgainAt) {}

  private final NewsReader reader;
  private final Clock clock;
  private final ReentrantLock reading = new ReentrantLock();
  private volatile Snapshot snapshot = new Snapshot(null, Instant.MIN);

  KnownClubs(NewsReader reader, Clock clock) {
    this.reader = reader;
    this.clock = clock;
  }

  /**
   * False only when the club surely does not exist. Without a list every id is accepted, so the
   * news from Redis still works when the database is down.
   */
  boolean accepts(String id) {
    // Only one request reads the list. The others don't wait for a slow database.
    if (!clock.instant().isBefore(snapshot.readAgainAt()) && reading.tryLock()) {
      try {
        snapshot = new Snapshot(read(), clock.instant().plus(KEEP));
      } finally {
        reading.unlock();
      }
    }
    Set<String> ids = snapshot.ids();
    return ids == null || ids.contains(id);
  }

  private Set<String> read() {
    try {
      return reader.clubs().stream().map(Club::id).collect(Collectors.toUnmodifiableSet());
    } catch (NewsUnavailableException e) {
      log.warn("The club list can't be read, so club ids are not checked for now", e);
      return null;
    }
  }
}
