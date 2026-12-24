package pt.sportsnews.backend.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class MailboxTest {

  private final BlockingQueue<String> read = new LinkedBlockingQueue<>();

  private String next() throws InterruptedException {
    return read.poll(5, TimeUnit.SECONDS);
  }

  @Test
  void keepsTheOrderAndGoesOnAfterAnError() throws Exception {
    try (var mailbox =
        new Mailbox<String>(
            10,
            "missed",
            message -> {
              read.add(message);
              throw new IllegalStateException("broken reader");
            })) {
      mailbox.offer("a");
      mailbox.offer("b");

      assertThat(next()).isEqualTo("a");
      assertThat(next()).isEqualTo("b");
    }
  }

  @Test
  void aFullMailboxTellsTheReaderThatItMissedSomething() throws Exception {
    var goOn = new CountDownLatch(1);
    try (var mailbox =
        new Mailbox<String>(
            2,
            "missed",
            message -> {
              read.add(message);
              await(goOn);
            })) {
      mailbox.offer("a");
      assertThat(next()).isEqualTo("a");
      mailbox.offer("b");
      mailbox.offer("c");
      mailbox.offer("d");
      mailbox.offer("e");
      goOn.countDown();

      assertThat(next()).isEqualTo("missed");
      assertThat(next()).isEqualTo("e");
    }
  }

  @Test
  void aClosedMailboxGivesNothingMoreAndDoesNotInterruptTheReader() throws Exception {
    var goOn = new CountDownLatch(1);
    var mailbox =
        new Mailbox<String>(
            2,
            "missed",
            message -> {
              await(goOn);
              read.add(message + Thread.currentThread().isInterrupted());
            });
    mailbox.offer("a");
    Thread.sleep(50);
    mailbox.offer("b");
    mailbox.close();
    mailbox.offer("c");
    goOn.countDown();

    assertThat(next()).isEqualTo("afalse");
    assertThat(read.poll(100, TimeUnit.MILLISECONDS)).isNull();
  }

  private static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
