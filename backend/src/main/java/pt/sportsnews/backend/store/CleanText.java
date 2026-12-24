package pt.sportsnews.backend.store;

import java.util.List;
import pt.sportsnews.backend.news.ArticlePart;
import pt.sportsnews.backend.news.ArticlePart.ItemList;
import pt.sportsnews.backend.news.ArticlePart.Paragraph;
import pt.sportsnews.backend.news.ArticlePart.Quote;
import pt.sportsnews.backend.news.ArticlePart.Subheading;
import pt.sportsnews.backend.news.NewsUnavailableException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the format of contracts/storage/clean-text.schema.json.
 *
 * <p>The exceptions have no cause, because a message of Jackson can contain the text.
 */
final class CleanText {

  private static final JsonMapper JSON = JsonMapper.shared();

  private CleanText() {}

  static List<ArticlePart> parse(byte[] json) {
    try {
      JsonNode root = JSON.readTree(json);
      long version = root.required("version").longValue();
      if (version != 1) {
        throw unreadable("version " + version);
      }
      return parts(root.required("blocks"));
    } catch (JacksonException e) {
      throw unreadable(e.getClass().getSimpleName());
    }
  }

  static List<ArticlePart> parts(JsonNode blocks) {
    try {
      return array(blocks).stream().map(CleanText::part).toList();
    } catch (JacksonException e) {
      throw unreadable(e.getClass().getSimpleName());
    }
  }

  private static ArticlePart part(JsonNode block) {
    return switch (block.required("type").stringValue()) {
      case "paragraph" -> new Paragraph(text(block));
      case "subheading" -> new Subheading(text(block));
      case "quote" -> new Quote(text(block));
      case "list" ->
          new ItemList(
              block.required("ordered").booleanValue(),
              array(block.required("items")).stream().map(CleanText::string).toList());
      case null, default -> throw unreadable("unknown block type");
    };
  }

  private static String text(JsonNode block) {
    return string(block.required("text"));
  }

  private static String string(JsonNode node) {
    if (!node.isString()) {
      throw unreadable("a text is missing");
    }
    return node.stringValue();
  }

  private static List<JsonNode> array(JsonNode node) {
    if (!node.isArray()) {
      throw unreadable("a list is missing");
    }
    return List.copyOf(node.values());
  }

  private static NewsUnavailableException unreadable(String reason) {
    return new NewsUnavailableException("The clean text can't be read: " + reason, null);
  }
}
