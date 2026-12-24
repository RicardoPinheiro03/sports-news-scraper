package pt.sportsnews.backend.store;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pt.sportsnews.backend.news.ArticlePart.Paragraph;
import pt.sportsnews.backend.news.NewsUnavailableException;

class TextStorageTest {

  private static final String KEY = TestArticle.TEXT_KEY;
  private static final byte[] TEXT =
      "{\"version\":1,\"blocks\":[{\"type\":\"paragraph\",\"text\":\"Olá\"}]}".getBytes(UTF_8);

  private TestS3 s3;

  @BeforeEach
  void start() throws Exception {
    s3 = new TestS3();
    s3.objects.put("/articles/" + KEY, TEXT);
  }

  @AfterEach
  void stop() {
    s3.close();
  }

  @Test
  void readsAnObjectUpToTheMaximumSize() {
    assertThat(s3.reader(TEXT.length).read(KEY)).containsExactly(new Paragraph("Olá"));
  }

  @Test
  void refusesALargerObjectAndDoesNotTryAgain() {
    assertThatThrownBy(() -> s3.reader(TEXT.length - 1).read(KEY))
        .isInstanceOf(NewsUnavailableException.class);
    assertThat(s3.requests).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "abola/raw/a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1",
        "abola/clean/../raw/a1",
        "abola/clean/a1",
        ""
      })
  void neverAsksForAnythingButACleanText(String key) {
    assertThatThrownBy(() -> s3.reader(1000).read(key))
        .isInstanceOf(NewsUnavailableException.class);
    assertThat(s3.requests).isEmpty();
  }

  @Test
  void reportsAMissingObject() {
    s3.objects.clear();
    assertThatThrownBy(() -> s3.reader(1000).read(KEY))
        .isInstanceOf(NewsUnavailableException.class);
  }

  @Test
  void reportsAnUnreadableObject() {
    s3.objects.put("/articles/" + KEY, "<html>".getBytes(UTF_8));
    assertThatThrownBy(() -> s3.reader(1000).read(KEY))
        .isInstanceOf(NewsUnavailableException.class);
  }

  @Test
  void reportsAStorageThatIsDown() {
    assertThatThrownBy(() -> TestS3.reader(TestStores.closedPort(), 1000).read(KEY))
        .isInstanceOf(NewsUnavailableException.class);
  }

  @Test
  void doesNotWaitLongForAStorageThatDoesNotAnswer() throws Exception {
    try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
      Instant start = Instant.now();
      assertThatThrownBy(() -> TestS3.reader(silent.getLocalPort(), 1000).read(KEY))
          .isInstanceOf(NewsUnavailableException.class);
      assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(8));
    }
  }
}
