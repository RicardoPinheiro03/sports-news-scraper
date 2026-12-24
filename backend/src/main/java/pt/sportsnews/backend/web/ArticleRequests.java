package pt.sportsnews.backend.web;

import jakarta.servlet.http.HttpServletRequest;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.Position;

/** Checks the values of a request, by the rules of the contract. */
@Component
class ArticleRequests {

  /**
   * What to list.
   *
   * @param after null for the first page
   */
  record ListRequest(ArticleFilter filter, Position after, int limit) {}

  static final Set<String> LIST_PARAMETERS =
      Set.of("club", "league", "newspaper", "q", "from", "to", "cursor", "limit");

  private static final int DEFAULT_LIMIT = 20;
  private static final int MAX_LIMIT = 100;
  private static final int MAX_TEXT_LENGTH = 100;

  private static final Pattern ID = Pattern.compile(LeagueSettings.ID_PATTERN);
  private static final Pattern NUMBER = Pattern.compile("[1-9][0-9]{0,18}");
  private static final Pattern WHITE_SPACE =
      Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
  // The date-time of RFC 3339. Java alone would accept more, such as a time without seconds.
  private static final Pattern DATE_TIME =
      Pattern.compile(
          "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?(Z|[+-]\\d{2}:\\d{2})",
          Pattern.CASE_INSENSITIVE);

  private final LeagueSettings leagues;
  private final KnownClubs clubs;

  ArticleRequests(LeagueSettings leagues, KnownClubs clubs) {
    this.leagues = leagues;
    this.clubs = clubs;
  }

  ListRequest list(HttpServletRequest request) {
    Map<String, String> values = parameters(request, LIST_PARAMETERS);

    List<Set<String>> clubGroups = new ArrayList<>();
    if (values.containsKey("club")) {
      clubGroups.add(Set.of(club(values.get("club"))));
    }
    if (values.containsKey("league")) {
      clubGroups.add(league(values.get("league")));
    }
    Instant from = time("from", values.get("from"));
    Instant to = time("to", values.get("to"));
    if (from != null && to != null && !from.isBefore(to)) {
      throw ApiException.badRequest("from must be before to.");
    }
    var filter =
        new ArticleFilter(
            clubGroups,
            text("newspaper", values.get("newspaper"), 1),
            words(values.get("q")),
            from,
            to);
    String cursor = values.get("cursor");
    return new ListRequest(
        filter, cursor == null ? null : Cursor.read(cursor), limit(values.get("limit")));
  }

  long articleId(HttpServletRequest request, String id) {
    parameters(request, Set.of());
    try {
      if (NUMBER.matcher(id).matches()) {
        return Long.parseLong(id);
      }
    } catch (NumberFormatException e) {
      // Too large: the same answer as below.
    }
    throw ApiException.badRequest("The article id must be a whole number from 1.");
  }

  private static Map<String, String> parameters(HttpServletRequest request, Set<String> allowed) {
    Map<String, String[]> all;
    try {
      all = request.getParameterMap();
    } catch (IllegalStateException e) {
      // Tomcat can't read the query, for example because of a wrong percent sign.
      throw ApiException.badRequest("The query cannot be read. Check how it is encoded.");
    }
    Map<String, String> values = new HashMap<>();
    all.forEach((name, value) -> {
      if (!allowed.contains(name)) {
        throw ApiException.badRequest(
            allowed.isEmpty()
                ? "This address has no query parameters."
                : "Unknown query parameter. Known are: "
                    + String.join(", ", new TreeSet<>(allowed))
                    + ".");
      }
      if (value.length != 1) {
        throw ApiException.badRequest(name + " can be used only once.");
      }
      values.put(name, value[0]);
    });
    return values;
  }

  private String club(String id) {
    checkId("club", id);
    if (!clubs.accepts(id)) {
      throw ApiException.badRequest("Unknown club. The known ones are in /api/v1/clubs.");
    }
    return id;
  }

  private Set<String> league(String id) {
    checkId("league", id);
    return leagues
        .find(id)
        .map(league -> Set.copyOf(league.clubs()))
        .orElseThrow(() ->
            ApiException.badRequest("Unknown league. The known ones are in /api/v1/leagues."));
  }

  private static void checkId(String name, String id) {
    if (id.length() > LeagueSettings.MAX_ID_LENGTH || !ID.matcher(id).matches()) {
      throw ApiException.badRequest(
          name + " must be an id: small letters, numbers and single hyphens, at most 60.");
    }
  }

  private static String text(String name, String value, int minLength) {
    if (value == null) {
      return null;
    }
    int length = value.codePointCount(0, value.length());
    if (length < minLength || length > MAX_TEXT_LENGTH) {
      throw ApiException.badRequest(
          name + " must have " + minLength + " to " + MAX_TEXT_LENGTH + " characters.");
    }
    if (value.codePoints().anyMatch(ArticleRequests::isNotText)) {
      throw ApiException.badRequest(name + " must not have control characters.");
    }
    return value;
  }

  private static boolean isNotText(int character) {
    return Character.isISOControl(character) || Character.getType(character) == Character.SURROGATE;
  }

  private static List<String> words(String q) {
    String text = text("q", q, 2);
    if (text == null) {
      return List.of();
    }
    List<String> words = WHITE_SPACE.splitAsStream(text).filter(word -> !word.isEmpty()).toList();
    // An accent alone would be an empty word for the database, which is in every title.
    if (words.isEmpty() || !words.stream().allMatch(ArticleRequests::hasLetterOrNumber)) {
      throw ApiException.badRequest("Each word of q must have a letter or a number.");
    }
    return words;
  }

  private static boolean hasLetterOrNumber(String word) {
    return word.codePoints().anyMatch(Character::isLetterOrDigit);
  }

  private static Instant time(String name, String value) {
    if (value == null) {
      return null;
    }
    try {
      if (DATE_TIME.matcher(value).matches()) {
        return OffsetDateTime.parse(value).toInstant();
      }
    } catch (DateTimeException e) {
      // For example 30 February: the same answer as below.
    }
    throw ApiException.badRequest(
        name
            + " must be a date and time with an offset, such as 2026-01-31T18:05:00Z."
            + " Write a plus sign as %2B.");
  }

  private static int limit(String value) {
    if (value == null) {
      return DEFAULT_LIMIT;
    }
    if (value.length() <= 3 && NUMBER.matcher(value).matches()) {
      int limit = Integer.parseInt(value);
      if (limit <= MAX_LIMIT) {
        return limit;
      }
    }
    throw ApiException.badRequest("limit must be a whole number from 1 to " + MAX_LIMIT + ".");
  }
}
