package pt.sportsnews.backend.web;

import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import pt.sportsnews.backend.news.NewsUnavailableException;

/** Turns each error into a problem of RFC 9457. The cause is only in the log. */
@RestControllerAdvice
class ApiErrors {

  private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);
  private static final String RETRY_SECONDS = "30";

  /** Spring Security answers these itself. */
  @ExceptionHandler({AuthenticationException.class, AccessDeniedException.class})
  void leaveToSpringSecurity(RuntimeException e) {
    throw e;
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> handle(ApiException e) {
    return problem(e.status(), e.getMessage(), new HttpHeaders());
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> handle(NewsUnavailableException e) {
    log.warn("The news can't be read", e);
    return problem(HttpStatus.SERVICE_UNAVAILABLE);
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> handle(Exception e, HttpServletResponse response) {
    if (response.isCommitted()) {
      log.warn("An answer was cut off", e);
      return null;
    }
    // Spring's own errors, such as a wrong method. Their texts can have internal details.
    if (e instanceof ErrorResponse error && error.getStatusCode().is4xxClientError()) {
      return problem(error.getStatusCode(), text(error.getStatusCode()), error.getHeaders());
    }
    log.error("Unexpected error", e);
    return problem(HttpStatus.INTERNAL_SERVER_ERROR);
  }

  static ResponseEntity<ProblemDetail> problem(HttpStatusCode status) {
    return problem(status, text(status), new HttpHeaders());
  }

  private static ResponseEntity<ProblemDetail> problem(
      HttpStatusCode status, String detail, HttpHeaders headers) {
    var answer =
        ResponseEntity.status(status)
            .headers(headers)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON);
    if (status.value() == HttpStatus.SERVICE_UNAVAILABLE.value()) {
      answer.header(HttpHeaders.RETRY_AFTER, RETRY_SECONDS);
    }
    ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
    if (body.getTitle() == null) {
      body.setTitle("Error");
    }
    return answer.body(body);
  }

  private static String text(HttpStatusCode status) {
    return switch (status.value()) {
      case 404 -> "There is nothing at this address.";
      case 405 -> "This address does not support this method.";
      case 503 -> "The news cannot be read now. Try again later.";
      default ->
          status.is4xxClientError()
              ? "The request is not valid."
              : "Something went wrong. Try again later.";
    };
  }
}
