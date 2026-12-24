package pt.sportsnews.backend.security;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/** Writes the error answers that the API description promises, without internal details. */
final class Problems {

  private Problems() {}

  static void signInRequired(HttpServletResponse response) throws IOException {
    write(response, HttpStatus.UNAUTHORIZED, "Sign-in required");
  }

  static void wrongCsrfToken(HttpServletResponse response) throws IOException {
    write(response, HttpStatus.FORBIDDEN, "The CSRF token is missing or wrong");
  }

  static void unavailable(HttpServletResponse response) throws IOException {
    write(response, HttpStatus.SERVICE_UNAVAILABLE, "Not available now, try again later");
  }

  private static void write(HttpServletResponse response, HttpStatus status, String title)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8);
    response.getWriter().write("{\"title\":\"%s\",\"status\":%d}".formatted(title, status.value()));
  }
}
