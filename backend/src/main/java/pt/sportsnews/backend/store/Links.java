package pt.sportsnews.backend.store;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Lets only links to the known newspapers through. */
final class Links {

  private static final Logger LOG = LoggerFactory.getLogger(Links.class);

  private final List<String> allowedHosts;

  Links(List<String> allowedHosts) {
    this.allowedHosts = List.copyOf(allowedHosts);
  }

  /** The link of an article, or empty when it is not allowed. */
  Optional<URI> check(long articleId, String link) {
    try {
      URI uri = new URI(link);
      if (isAllowed(uri)) {
        return Optional.of(uri);
      }
    } catch (URISyntaxException e) {
      // The same as a link that is not allowed. The message of the exception has the link.
    }
    LOG.warn("Article {} is not shown, because its link is not allowed", articleId);
    return Optional.empty();
  }

  private boolean isAllowed(URI uri) {
    if (!"https".equalsIgnoreCase(uri.getScheme())
        || uri.getHost() == null
        || uri.getRawUserInfo() != null
        || (uri.getPort() != -1 && uri.getPort() != 443)) {
      return false;
    }
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    return allowedHosts.stream()
        .anyMatch(allowed -> host.equals(allowed) || host.endsWith("." + allowed));
  }
}
