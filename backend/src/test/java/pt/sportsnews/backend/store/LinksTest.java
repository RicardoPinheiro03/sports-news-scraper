package pt.sportsnews.backend.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LinksTest {

  private final Links links = new Links(List.of("abola.pt", "sapo.pt"));

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://abola.pt/x",
        "https://www.abola.pt/x?a=1#b",
        "https://desporto.SAPO.pt/x",
        "HTTPS://www.abola.pt:443/x"
      })
  void allowsHttpsLinksToTheNewspapers(String link) {
    assertThat(links.check(1, link)).contains(URI.create(link));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://www.abola.pt/x",
        "javascript:alert(1)",
        "//www.abola.pt/x",
        "/x",
        "",
        "https:///x",
        "https://example.com/x",
        "https://notabola.pt/x",
        "https://abola.pt.example.com/x",
        "https://abola.pt@example.com/x",
        "https://user@abola.pt/x",
        "https://@abola.pt/x",
        "https://abola.pt:8443/x",
        "https://abola.pt\\@example.com/x",
        "https://abola.pt/a b",
        "https://ábola.pt/x"
      })
  void refusesOtherLinks(String link) {
    assertThat(links.check(1, link)).isEmpty();
  }

  @Test
  void refusesOtherWebsitesThatAreNotInTheSettings() {
    assertThat(links.check(1, "https://www.record.pt/x")).isEmpty();
  }
}
