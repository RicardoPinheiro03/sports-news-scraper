package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import pt.sportsnews.backend.news.Club;
import pt.sportsnews.backend.news.FakeNewsReader;
import pt.sportsnews.backend.news.NewsUnavailableException;

class KnownClubsTest {

  private final FakeNewsReader reader = new FakeNewsReader();
  private final MovableClock clock = new MovableClock();
  private final KnownClubs clubs = new KnownClubs(reader, clock);

  @BeforeEach
  void addAClub() {
    reader.clubs.add(new Club("benfica", "Benfica"));
  }

  @Test
  void keepsTheListForAShortTime() {
    assertThat(clubs.accepts("benfica")).isTrue();
    assertThat(clubs.accepts("porto")).isFalse();
    reader.clubs.add(new Club("porto", "Porto"));
    assertThat(clubs.accepts("porto")).isFalse();
    assertThat(reader.clubReads).isEqualTo(1);

    clock.move(KnownClubs.KEEP);

    assertThat(clubs.accepts("porto")).isTrue();
    assertThat(reader.clubReads).isEqualTo(2);
  }

  @Test
  void acceptsEveryIdWithoutAList() {
    reader.clubFailure = new NewsUnavailableException("down", null);

    assertThat(clubs.accepts("porto")).isTrue();
    assertThat(clubs.accepts("porto")).isTrue();
    assertThat(reader.clubReads).as("does not ask a broken database each time").isEqualTo(1);

    reader.clubFailure = null;
    clock.move(KnownClubs.KEEP);

    assertThat(clubs.accepts("porto")).isFalse();
  }

  @Test
  void anUnexpectedErrorIsNotHidden() {
    reader.clubFailure = new IllegalStateException("bug");

    assertThatThrownBy(() -> clubs.accepts("porto")).isInstanceOf(IllegalStateException.class);

    reader.clubFailure = null;
    assertThat(clubs.accepts("porto")).as("reads again after the error").isFalse();
  }

  @Test
  @Timeout(10)
  void nobodyWaitsForASlowDatabase() throws InterruptedException {
    var reading = new CountDownLatch(1);
    var answer = new CountDownLatch(1);
    var slow =
        new FakeNewsReader() {
          @Override
          public List<Club> clubs() {
            reading.countDown();
            try {
              answer.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
            return List.of();
          }
        };
    var slowClubs = new KnownClubs(slow, clock);
    Thread first = Thread.ofVirtual().start(() -> slowClubs.accepts("benfica"));
    assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();

    assertThat(slowClubs.accepts("benfica")).isTrue();

    answer.countDown();
    first.join();
    assertThat(slowClubs.accepts("benfica")).isFalse();
  }
}
