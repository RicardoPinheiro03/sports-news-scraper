package pt.sportsnews.backend.store;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;
import pt.sportsnews.backend.news.ArticlePart;
import pt.sportsnews.backend.news.NewsUnavailableException;
import software.amazon.awssdk.core.exception.NonRetryableException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;

/** Reads the clean text of articles from S3. */
final class TextStorage {

  /** Raw objects are untrusted HTML, so they must never be read here. */
  private static final Pattern CLEAN_KEY = Pattern.compile("[a-z0-9_-]+/clean/[0-9a-f]{64}");

  private final S3Client s3;
  private final String bucket;
  private final int maxBytes;

  TextStorage(S3Client s3, String bucket, int maxBytes) {
    this.s3 = s3;
    this.bucket = bucket;
    this.maxBytes = maxBytes;
  }

  List<ArticlePart> read(String key) {
    if (!CLEAN_KEY.matcher(key).matches()) {
      throw new NewsUnavailableException("The key is not the key of a clean text", null);
    }
    byte[] json;
    try {
      json =
          s3.getObject(
              request -> request.bucket(bucket).key(key), (response, body) -> readLimited(body));
    } catch (SdkException e) {
      throw new NewsUnavailableException("The article storage can't be read", e);
    }
    return CleanText.parse(json);
  }

  private byte[] readLimited(AbortableInputStream body) throws IOException {
    byte[] bytes = body.readNBytes(maxBytes + 1);
    if (bytes.length > maxBytes) {
      body.abort();
      throw NonRetryableException.create("The object is larger than " + maxBytes + " bytes");
    }
    return bytes;
  }
}
