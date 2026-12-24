package pt.sportsnews.backend.news;

import java.util.List;

/** One part of the clean text. It is always plain text, never HTML. */
public sealed interface ArticlePart {

  record Paragraph(String text) implements ArticlePart {}

  record Subheading(String text) implements ArticlePart {}

  record Quote(String text) implements ArticlePart {}

  record ItemList(boolean ordered, List<String> items) implements ArticlePart {
    public ItemList {
      items = List.copyOf(items);
    }
  }
}
