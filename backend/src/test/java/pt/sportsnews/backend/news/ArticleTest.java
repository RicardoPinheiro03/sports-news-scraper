package pt.sportsnews.backend.news;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArticleTest {

  private static final Instant PUBLISHED = Instant.parse("2026-01-02T10:00:00Z");
  private static final Instant SEEN = Instant.parse("2026-01-02T10:05:00Z");

  private static final Instant SORT = Instant.parse("2026-01-02T09:00:00Z");

  private static ArticleSummary summary(boolean hasText) {
    return new ArticleSummary(
        7,
        "A Bola",
        "Título inventado",
        URI.create("https://www.abola.pt/x"),
        false,
        hasText,
        PUBLISHED,
        SEEN,
        SEEN,
        SORT,
        List.of("benfica"));
  }

  @Test
  void itsPositionIsItsSortTimeAndId() {
    assertThat(summary(true).position()).isEqualTo(new Position(SORT, 7));
  }

  @Test
  void refusesATextThatDoesNotMatchTheSummary() {
    assertThatThrownBy(() -> new Article(summary(true), null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Article(summary(false), List.of()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
