package pt.sportsnews.backend.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What the owner does in the admin console, with the same admin API. */
final class KeycloakAdmin {

  private static final JsonMapper JSON = new JsonMapper();

  private final String server;
  private final String password;

  KeycloakAdmin(String server, String password) {
    this.server = server;
    this.password = password;
  }

  JsonNode get(String path) {
    return JSON.readTree(call("GET", path, null));
  }

  void post(String path, Object body) {
    call("POST", path, body);
  }

  void put(String path, Object body) {
    call("PUT", path, body);
  }

  void delete(String path) {
    call("DELETE", path, null);
  }

  /** Adds an account and gives its id. */
  String addUser(String realm, String name, String email, String password, boolean temporary) {
    post(
        "/" + realm + "/users",
        Map.of(
            "username",
            name,
            "email",
            email,
            "enabled",
            true,
            "credentials",
            List.of(Map.of("type", "password", "value", password, "temporary", temporary))));
    return userId(realm, name);
  }

  /** Adds an account without a password, as for a Google user. */
  String addUser(String realm, String name) {
    post("/" + realm + "/users", Map.of("username", name, "enabled", true));
    return userId(realm, name);
  }

  JsonNode users(String realm, String name) {
    return get("/" + realm + "/users?exact=true&username=" + name);
  }

  private String userId(String realm, String name) {
    return users(realm, name).get(0).get("id").asString();
  }

  private String call(String method, String path, Object body) {
    HttpResponse<String> answer =
        new Browser()
            .send(
                method,
                server + "/admin/realms" + path,
                body == null
                    ? BodyPublishers.noBody()
                    : BodyPublishers.ofString(JSON.writeValueAsString(body)),
                "Authorization",
                "Bearer " + token(),
                "Content-Type",
                "application/json");
    assertThat(answer.statusCode())
        .as("%s %s: %s", method, path, answer.body())
        .isBetween(200, 299);
    return answer.body();
  }

  private String token() {
    HttpResponse<String> answer =
        new Browser()
            .submit(
                server + "/realms/master/protocol/openid-connect/token",
                Map.of(
                    "client_id", "admin-cli",
                    "grant_type", "password",
                    "username", "admin",
                    "password", password));
    return JSON.readTree(answer.body()).get("access_token").asString();
  }
}
