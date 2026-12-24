package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.Reader;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Checks an answer against {@code contracts/api/openapi.yaml}. */
final class ApiDescription {

  private static final String LOCATION = "https://sports-news.invalid/openapi.json";

  private final JsonNode document;
  private final SchemaRegistry schemas;

  ApiDescription() {
    JsonMapper json = new JsonMapper();
    try (Reader file = Files.newBufferedReader(Path.of("../contracts/api/openapi.yaml"))) {
      document = json.valueToTree(new Yaml().load(file));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    String text = json.writeValueAsString(document);
    schemas =
        SchemaRegistry.withDefaultDialect(
            SpecificationVersion.DRAFT_2020_12, builder -> builder.schemas(Map.of(LOCATION, text)));
  }

  /** The status, the content type and the body must be as described for this address. */
  void check(String method, String path, HttpResponse<String> answer) {
    String place =
        "/paths/%s/%s/responses/%d"
            .formatted(escape(path), method.toLowerCase(Locale.ROOT), answer.statusCode());
    JsonNode described = document.at(place);
    assertThat(described.isMissingNode())
        .as("%s %s may answer %d", method, path, answer.statusCode())
        .isFalse();
    if (described.has("$ref")) {
      place = described.get("$ref").asString().substring(1);
    }
    JsonNode content = document.at(place + "/content");
    String type = answer.headers().firstValue("Content-Type").orElseThrow().split(";")[0];
    assertThat(content.propertyNames()).containsExactly(type);
    Schema schema =
        schemas.getSchema(
            SchemaLocation.of(LOCATION + "#" + place + "/content/" + escape(type) + "/schema"));
    assertThat(schema.validate(answer.body(), InputFormat.JSON)).isEmpty();
  }

  private static String escape(String key) {
    return key.replace("~", "~0").replace("/", "~1");
  }
}
