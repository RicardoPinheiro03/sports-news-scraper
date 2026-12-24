package pt.sportsnews.backend.web;

import org.springframework.http.HttpStatus;

/** Ends a request with an error. The client sees the detail, so it never has internal details. */
class ApiException extends RuntimeException {

  private final HttpStatus status;

  ApiException(HttpStatus status, String detail) {
    super(detail);
    this.status = status;
  }

  static ApiException badRequest(String detail) {
    return new ApiException(HttpStatus.BAD_REQUEST, detail);
  }

  HttpStatus status() {
    return status;
  }
}
