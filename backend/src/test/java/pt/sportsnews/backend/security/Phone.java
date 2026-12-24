package pt.sportsnews.backend.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.util.HashSet;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** An authenticator app (TOTP, RFC 6238). It never gives the same code twice. */
final class Phone {

  private static final long STEP_MILLIS = 30_000;

  private final byte[] secret;
  private final Set<Long> used = new HashSet<>();

  Phone(String secret) {
    this.secret = secret.getBytes(StandardCharsets.UTF_8);
  }

  /** Keycloak also accepts the code before and after the current one, so waiting is seldom. */
  String nextCode() {
    while (true) {
      long now = Clock.systemUTC().millis() / STEP_MILLIS;
      for (long step = now; step <= now + 1; step++) {
        if (used.add(step)) {
          return code(step);
        }
      }
      sleep();
    }
  }

  /** A code that is wrong now. */
  String wrongCode() {
    return code(1);
  }

  private String code(long step) {
    try {
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(secret, "HmacSHA1"));
      ByteBuffer hash =
          ByteBuffer.wrap(mac.doFinal(ByteBuffer.allocate(Long.BYTES).putLong(step).array()));
      int offset = hash.get(hash.capacity() - 1) & 0xf;
      return "%06d".formatted((hash.getInt(offset) & Integer.MAX_VALUE) % 1_000_000);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void sleep() {
    try {
      Thread.sleep(500);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
