package pt.sportsnews.backend.store;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pt.sportsnews.backend.news.ArticlePart;
import pt.sportsnews.backend.news.NewsUnavailableException;

class CleanTextTest {

  private static List<ArticlePart> parse(String json) {
    return CleanText.parse(json.getBytes(UTF_8));
  }

  @Test
  void readsAllBlockTypes() {
    String json =
        """
        {"version": 1, "blocks": [
          {"type": "subheading", "text": "Subtítulo"},
          {"type": "paragraph", "text": "Um <b>texto</b>"},
          {"type": "quote", "text": "Uma citação"},
          {"type": "list", "ordered": false, "items": ["a", "b"]}
        ]}
        """;
    Contracts.checked(Contracts.CLEAN_TEXT, json);

    assertThat(parse(json))
        .containsExactly(
            new ArticlePart.Subheading("Subtítulo"),
            new ArticlePart.Paragraph("Um <b>texto</b>"),
            new ArticlePart.Quote("Uma citação"),
            new ArticlePart.ItemList(false, List.of("a", "b")));
  }

  @Test
  void readsATextWithoutBlocks() {
    assertThat(parse(Contracts.checked(Contracts.CLEAN_TEXT, "{\"version\":1,\"blocks\":[]}")))
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "segredo",
        "null",
        "[]",
        "{}",
        "{\"blocks\":[]}",
        "{\"version\":2,\"blocks\":[]}",
        "{\"version\":\"1\",\"blocks\":[]}",
        "{\"version\":1}",
        "{\"version\":1,\"blocks\":null}",
        "{\"version\":1,\"blocks\":{}}",
        "{\"version\":1,\"blocks\":[\"segredo\"]}",
        "{\"version\":1,\"blocks\":[{\"text\":\"segredo\"}]}",
        "{\"version\":1,\"blocks\":[{\"type\":null,\"text\":\"segredo\"}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"video\",\"text\":\"segredo\"}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"paragraph\"}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"paragraph\",\"text\":null}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"paragraph\",\"text\":5}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"list\",\"items\":[]}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"list\",\"ordered\":\"segredo\",\"items\":[]}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"list\",\"ordered\":true,\"items\":\"segredo\"}]}",
        "{\"version\":1,\"blocks\":[{\"type\":\"list\",\"ordered\":true,\"items\":[null]}]}"
      })
  void refusesAnythingElseWithoutShowingTheText(String json) {
    assertThatThrownBy(() -> parse(json))
        .isInstanceOf(NewsUnavailableException.class)
        .hasNoCause()
        .message()
        .doesNotContain("segredo");
  }
}
