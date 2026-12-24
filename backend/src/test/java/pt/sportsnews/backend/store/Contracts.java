package pt.sportsnews.backend.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** The files in contracts/storage. */
final class Contracts {

  private static final Path FOLDER = Path.of("../contracts/storage").toAbsolutePath().normalize();
  private static final String BASE = "https://contracts.test/";
  static final String REDIS_ARTICLE = "redis-article.schema.json";
  static final String CLEAN_TEXT = "clean-text.schema.json";

  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          registry ->
              registry.schemas(
                  Map.of(
                      BASE + REDIS_ARTICLE, read(REDIS_ARTICLE),
                      BASE + CLEAN_TEXT, read(CLEAN_TEXT))));

  private Contracts() {}

  static Path file(String name) {
    return FOLDER.resolve(name);
  }

  /** Returns the JSON when it follows the schema. */
  static String checked(String schema, String json) {
    assertThat(SCHEMAS.getSchema(SchemaLocation.of(BASE + schema)).validate(json, InputFormat.JSON))
        .isEmpty();
    return json;
  }

  private static String read(String name) {
    try {
      return Files.readString(file(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
