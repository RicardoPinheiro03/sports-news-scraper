package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import pt.sportsnews.backend.news.NewsUnavailableException;

@ExtendWith(OutputCaptureExtension.class)
class ApiErrorsTest extends ApiTest {

  private static final String SECRET = "SELECT secret FROM /var/lib/table";

  private static void assertProblem(HttpResponse<String> answer, int status) {
    assertThat(answer.statusCode()).isEqualTo(status);
    assertThat(answer.headers().allValues("Content-Type"))
        .containsExactly("application/problem+json");
    var problem = Contract.checkSchema("Problem", answer.body());
    assertThat(problem.path("status").asInt()).isEqualTo(status);
    assertThat(problem.path("detail").asString()).isNotBlank();
    assertThat(answer.body())
        .doesNotContainIgnoringCase("exception", "secret", "SELECT", "/var", "trace");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"/api/v1/articles", "/api/v1/articles/7", "/api/v1/clubs", "/api/v1/websites"})
  void newsThatCannotBeReadGives503(String address, CapturedOutput output) {
    reader.failure = new NewsUnavailableException(SECRET, new IllegalStateException("cause"));

    var answer = get(address);

    assertProblem(answer, 503);
    Contract.check(address.replace("7", "{id}"), answer);
    assertThat(answer.headers().firstValue("Retry-After")).hasValue("30");
    assertThat(output).contains(SECRET);
  }

  @Test
  void leaguesWorkWithoutAnyDatabase() {
    reader.failure = new NewsUnavailableException(SECRET, null);

    assertThat(get("/api/v1/leagues").statusCode()).isEqualTo(200);
  }

  @Test
  void anUnexpectedErrorGives500AndIsLogged(CapturedOutput output) {
    reader.failure = new IllegalStateException(SECRET);

    assertProblem(get("/api/v1/articles"), 500);
    assertThat(output).contains(SECRET);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/", "/api/v1/unknown", "/api/v1/articles/7/text", "/error"})
  void anUnknownAddressGives404(String address) {
    assertProblem(get(address), 404);
    assertProblem(send(request(address).POST(BodyPublishers.noBody())), 404);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/v1/articles", "/api/v1/articles/live", "/api/v1/clubs"})
  void aWrongMethodGives405(String address) {
    var answer = send(request(address).POST(BodyPublishers.noBody()));

    assertProblem(answer, 405);
    assertThat(answer.headers().firstValue("Allow")).hasValue("GET");
  }

  @Test
  void anErrorOutsideTheControllersIsAProblemToo() {
    assertProblem(
        send(request("/api/v1/clubs").header(WebTestApp.BROKEN_FILTER_HEADER, "yes")), 500);
  }

  @RestController
  static class DeniedController {

    @GetMapping("/denied")
    void denied() {
      throw new AccessDeniedException("denied");
    }

    @GetMapping("/unknown-user")
    void unknownUser() {
      throw new BadCredentialsException("unknown");
    }
  }

  @Test
  void leavesTheErrorsOfTheSignInToSpringSecurity() {
    var mvc =
        MockMvcBuilders.standaloneSetup(new DeniedController())
            .setControllerAdvice(new ApiErrors())
            .build();

    assertThatThrownBy(() -> mvc.perform(MockMvcRequestBuilders.get("/denied")))
        .hasRootCauseInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> mvc.perform(MockMvcRequestBuilders.get("/unknown-user")))
        .hasRootCauseInstanceOf(BadCredentialsException.class);
  }
}
