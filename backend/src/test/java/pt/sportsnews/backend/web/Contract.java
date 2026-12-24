package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Reads {@code contracts/api/openapi.yaml} and checks real answers against it. */
public final class Contract {

  private static final JsonMapper JSON = new JsonMapper();
  private static final JsonNode API = read();
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);

  private Contract() {}

  private static JsonNode read() {
    try {
      Object yaml =
          new Yaml().load(Files.readString(Path.of("..", "contracts", "api", "openapi.yaml")));
      return JSON.valueToTree(yaml);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Every operation, such as {@code GET /api/v1/clubs}. */
  public static Set<String> operations() {
    Set<String> operations = new TreeSet<>();
    API.path("paths")
        .properties()
        .forEach(path ->
            path.getValue()
                .propertyNames()
                .forEach(method ->
                    operations.add(method.toUpperCase(Locale.ROOT) + " " + path.getKey())));
    return operations;
  }

  static Set<String> queryParameters(String path) {
    Set<String> names = new TreeSet<>();
    for (JsonNode parameter : API.path("paths").path(path).path("get").path("parameters")) {
      if (parameter.path("in").asString().equals("query")) {
        names.add(parameter.path("name").asString());
      }
    }
    return names;
  }

  /** The same for a GET. */
  static JsonNode check(String path, HttpResponse<String> answer) {
    return check("GET", path, answer);
  }

  /** Check the status, the content type and the JSON, and give the JSON back. */
  public static JsonNode check(String method, String path, HttpResponse<String> answer) {
    JsonNode response =
        API.path("paths")
            .path(path)
            .path(method.toLowerCase(Locale.ROOT))
            .path("responses")
            .path(String.valueOf(answer.statusCode()));
    assertThat(response.isMissingNode())
        .as("%s %s can give %s: %s", method, path, answer.statusCode(), answer.body())
        .isFalse();
    if (response.has("$ref")) {
      response = API.at(response.path("$ref").asString().substring(1));
    }
    String type = answer.headers().firstValue("Content-Type").orElseThrow().split(";")[0];
    JsonNode schema = response.path("content").path(type).path("schema");
    assertThat(schema.isMissingNode()).as("%s can give %s", path, type).isFalse();
    JsonNode body = JSON.readTree(answer.body());
    check(schema, body);
    return body;
  }

  /** Check JSON against one of the named schemas. */
  public static JsonNode checkSchema(String name, String json) {
    JsonNode body = JSON.readTree(json);
    check(API.path("components").path("schemas").path(name), body);
    return body;
  }

  private static void check(JsonNode schema, JsonNode body) {
    // The names after "#/components/" are looked up in the schema itself.
    ObjectNode whole = ((ObjectNode) schema.deepCopy());
    whole.set("components", API.path("components"));
    Schema compiled = SCHEMAS.getSchema(whole);
    assertThat(
            compiled.validate(
                body,
                context -> context.executionConfig(config -> config.formatAssertionsEnabled(true))))
        .as("%s", body)
        .isEmpty();
  }
}
