package pt.sportsnews.backend.news;

/** The news can't be read now, because a database or a storage does not answer. */
public class NewsUnavailableException extends RuntimeException {

  public NewsUnavailableException(String message, Throwable cause) {
    super(message, cause);
  }
}
