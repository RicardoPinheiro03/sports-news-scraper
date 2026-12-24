package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import pt.sportsnews.backend.news.Position;

class CursorTest {

  private static String cursor(int version, long second, int nano, long id) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(
            ByteBuffer.allocate(21)
                .put((byte) version)
                .putLong(second)
                .putInt(nano)
                .putLong(id)
                .array());
  }

  @ParameterizedTest
  @CsvSource({
    "2026-01-31T18:05:00.123456789Z, 1",
    "1969-12-31T23:59:59.5Z, 9223372036854775807",
    "2026-01-31T18:05:00Z, 42"
  })
  void readsWhatItWrote(Instant time, long id) {
    var position = new Position(time, id);

    assertThat(Cursor.write(position)).matches("[A-Za-z0-9_-]{28}");
    assertThat(Cursor.read(Cursor.write(position))).isEqualTo(position);
  }

  @ParameterizedTest
  @CsvSource({
    "0, 0, 0, 1",
    "2, 0, 0, 1",
    "1, 9223372036854775807, 0, 1",
    "1, -9223372036854775808, 0, 1",
    "1, 0, -1, 1",
    "1, 0, 1000000000, 1",
    "1, 0, 0, 0",
    "1, 0, 0, -1"
  })
  void refusesWrongContent(int version, long second, int nano, long id) {
    assertBroken(cursor(version, second, nano, id));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "a", "abcd", "não", "AQAAAABpfkXAAAAAAAAAAAAAAAA=", "+/+/"})
  void refusesAnotherText(String text) {
    assertBroken(text);
  }

  @Test
  void refusesACursorWithExtraText() {
    assertBroken(cursor(1, 0, 0, 1) + "AAAA");
    assertBroken(cursor(1, 0, 0, 1) + "=");
  }

  private static void assertBroken(String text) {
    assertThatThrownBy(() -> Cursor.read(text))
        .isInstanceOf(ApiException.class)
        .hasMessageStartingWith("cursor is not valid");
  }
}
