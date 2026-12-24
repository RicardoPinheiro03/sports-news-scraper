package pt.sportsnews.backend.web;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import pt.sportsnews.backend.news.Position;

/** Writes a position as a short text for the client, and reads it back. */
final class Cursor {

  private static final byte VERSION = 1;
  private static final int BYTES = 1 + Long.BYTES + Integer.BYTES + Long.BYTES;
  private static final int NANOS_PER_SECOND = 1_000_000_000;

  // Far enough for all news, and safe for every database.
  private static final long MIN_SECOND = Instant.parse("0001-01-01T00:00:00Z").getEpochSecond();
  private static final long MAX_SECOND = Instant.parse("9999-12-31T23:59:59Z").getEpochSecond();

  private Cursor() {}

  static String write(Position position) {
    byte[] bytes =
        ByteBuffer.allocate(BYTES)
            .put(VERSION)
            .putLong(position.time().getEpochSecond())
            .putInt(position.time().getNano())
            .putLong(position.id())
            .array();
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** Read a text that {@link #write} made. Anything else is a bad request. */
  static Position read(String text) {
    byte[] bytes;
    try {
      bytes = Base64.getUrlDecoder().decode(text);
    } catch (IllegalArgumentException e) {
      throw broken();
    }
    if (bytes.length != BYTES) {
      throw broken();
    }
    ByteBuffer buffer = ByteBuffer.wrap(bytes);
    byte version = buffer.get();
    long second = buffer.getLong();
    int nano = buffer.getInt();
    long id = buffer.getLong();
    if (version != VERSION
        || second < MIN_SECOND
        || second > MAX_SECOND
        || nano < 0
        || nano >= NANOS_PER_SECOND
        || id < 1) {
      throw broken();
    }
    return new Position(Instant.ofEpochSecond(second, nano), id);
  }

  private static ApiException broken() {
    return ApiException.badRequest(
        "cursor is not valid. Use the nextCursor of the page before, or leave it out.");
  }
}
