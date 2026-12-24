package pt.sportsnews.backend.news;

import java.net.URI;
import java.time.Instant;
import java.util.List;

/** Articles that are made up, for tests. */
public final class TestNews {

  public static final Instant PUBLISHED = Instant.parse("2026-01-31T18:05:00Z");
  public static final Instant SEEN = Instant.parse("2026-01-31T18:10:00.123456Z");

  private TestNews() {}

  /** A free article with every kind of text. */
  public static Article free(long id, String title) {
    return new Article(
        new ArticleSummary(
            id,
            "Jornal Inventado",
            title,
            URI.create("https://jornal.example/noticia/" + id),
            false,
            true,
            PUBLISHED,
            SEEN,
            SEEN,
            PUBLISHED,
            List.of("benfica", "porto")),
        List.of(
            new ArticlePart.Paragraph("Um parágrafo inventado."),
            new ArticlePart.Subheading("Um subtítulo"),
            new ArticlePart.Quote("Uma citação"),
            new ArticlePart.ItemList(true, List.of("Primeiro", "Segundo"))));
  }

  /** An article without a text, a time or a club. */
  public static Article bare(long id) {
    return new Article(
        new ArticleSummary(
            id,
            "Jornal Inventado",
            "Título sem mais nada",
            URI.create("https://jornal.example/noticia/" + id),
            null,
            false,
            null,
            SEEN,
            SEEN,
            SEEN,
            List.of()),
        null);
  }
}
