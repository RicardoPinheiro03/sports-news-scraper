package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.FakeNewsReader.Question;
import pt.sportsnews.backend.news.Position;
import pt.sportsnews.backend.news.TestNews;
import pt.sportsnews.backend.news.WebsiteStatus;
import tools.jackson.databind.json.JsonMapper;

class NewsControllerTest extends ApiTest {

  private static final String LIST = "/api/v1/articles";
  private static final String ARTICLE = "/api/v1/articles/{id}";

  private static void assertJson(Object actual, String expected) {
    assertThat(actual).isEqualTo(new JsonMapper().readTree(expected));
  }

  private Question onlyQuestion() {
    assertThat(reader.questions).hasSize(1);
    return reader.questions.getFirst();
  }

  @Test
  void listsArticles() {
    reader.articles.add(TestNews.free(7, "Título inventado"));
    reader.articles.add(TestNews.bare(6));

    var page = Contract.check(LIST, get(LIST));

    assertJson(
        page,
        """
        {"articles": [
          {"id": 7, "newspaper": "Jornal Inventado", "title": "Título inventado",
           "url": "https://jornal.example/noticia/7", "isPremium": false, "opensIn": "app",
           "publishedAt": "2026-01-31T18:05:00Z", "firstSeenAt": "2026-01-31T18:10:00.123456Z",
           "updatedAt": "2026-01-31T18:10:00.123456Z", "clubs": ["benfica", "porto"]},
          {"id": 6, "newspaper": "Jornal Inventado", "title": "Título sem mais nada",
           "url": "https://jornal.example/noticia/6", "isPremium": null, "opensIn": "newspaper",
           "publishedAt": null, "firstSeenAt": "2026-01-31T18:10:00.123456Z",
           "updatedAt": "2026-01-31T18:10:00.123456Z", "clubs": []}],
         "nextCursor": null}
        """);
    assertThat(onlyQuestion()).isEqualTo(new Question(ArticleFilter.ALL, null, 20));
  }

  @Test
  void theCursorOfAPageStartsTheNextOne() {
    reader.next = new Position(TestNews.SEEN, 7);
    String cursor = Contract.check(LIST, get(LIST)).path("nextCursor").asString();
    reader.questions.clear();

    Contract.check(LIST, get(LIST + "?limit=100&cursor=" + cursor));

    assertThat(onlyQuestion()).isEqualTo(new Question(ArticleFilter.ALL, reader.next, 100));
  }

  @Test
  void passesOnEveryFilter() {
    Contract.check(
        LIST,
        get(
            LIST
                + "?club=benfica&league=primeira-liga&newspaper=A%20Bola&q=%20golo%C2%A0%20Luz+"
                + "&from=2026-01-31T18:05:00%2B01:00&to=2026-02-01T00:00:00.5Z&limit=1"));

    Question question = onlyQuestion();
    assertThat(question.limit()).isEqualTo(1);
    assertThat(question.filter().newspaper()).isEqualTo("A Bola");
    assertThat(question.filter().words()).containsExactly("golo", "Luz");
    assertThat(question.filter().from()).isEqualTo(Instant.parse("2026-01-31T17:05:00Z"));
    assertThat(question.filter().to()).isEqualTo(Instant.parse("2026-02-01T00:00:00.5Z"));
    assertThat(question.filter().clubGroups()).hasSize(2);
    assertThat(question.filter().clubGroups().getFirst()).isEqualTo(Set.of("benfica"));
    assertThat(question.filter().clubGroups().getLast())
        .hasSize(18)
        .contains("benfica", "vitoria-de-guimaraes");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "club=unknown-club",
        "club=",
        "club=Benfica",
        "club=benfica-",
        "club=a--b",
        "league=unknown-league",
        "league=",
        "league=Primeira",
        "newspaper=",
        "newspaper=A%00Bola",
        "newspaper=A%0ABola",
        "q=a",
        "q=%20%20%20",
        "q=%CC%81%CC%81",
        "q=golo%20%CC%81",
        "q=golo%09luz",
        "q=golo%7F",
        "from=2026-01-31",
        "from=2026-01-31T18:05:00",
        "from=2026-01-31T18:05Z",
        "from=2026-01-31T18:05:00+01:00",
        "from=2026-02-30T18:05:00Z",
        "from=2026-01-31T18:05:00%2B99:00",
        "to=",
        "to=tomorrow",
        "from=2026-01-31T18:05:00Z&to=2026-01-31T18:05:00Z",
        "from=2026-01-31T19:00:00Z&to=2026-01-31T19:30:00%2B01:00",
        "cursor=",
        "cursor=abc",
        "cursor=***",
        "limit=0",
        "limit=101",
        "limit=-1",
        "limit=1.5",
        "limit=",
        "limit=ten",
        "limit=99999999999999999999",
        "limit=%D9%A1",
        "limit=1&limit=2",
        "club=benfica&club=benfica",
        "unknown=1",
        "Club=benfica",
        "q=%FF",
      })
  void refusesAWrongValue(String query) {
    var problem = Contract.check(LIST, get(LIST + "?" + query));

    assertThat(problem.path("status").asInt()).isEqualTo(400);
    assertThat(problem.path("detail").asString())
        .isNotBlank()
        .doesNotContainIgnoringCase("exception", "java", "tomcat", "pt.sportsnews");
    assertThat(reader.questions).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"%ZZ", "%4", "%"})
  void refusesAQueryThatIsNotEncodedWell(String q) throws IOException {
    // Java's own client refuses to send this.
    try (var socket = new Socket("localhost", port)) {
      socket
          .getOutputStream()
          .write(
              ("GET " + LIST + "?q=" + q + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
                  .getBytes(StandardCharsets.US_ASCII));
      String answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

      assertThat(answer)
          .startsWith("HTTP/1.1 400")
          .contains("application/problem+json", "The query cannot be read");
    }
  }

  @Test
  void checksTheLongestTexts() {
    // An emoji is one character for the contract, but two in Java.
    String longest = URLEncoder.encode("a" + "⚽".repeat(99), StandardCharsets.UTF_8);

    for (String name : List.of("q", "newspaper")) {
      assertThat(get(LIST + "?" + name + "=" + longest).statusCode()).isEqualTo(200);
      assertThat(get(LIST + "?" + name + "=" + longest + "a").statusCode()).isEqualTo(400);
    }
    assertThat(get(LIST + "?club=" + "a".repeat(61)).body()).contains("club must be an id");
  }

  @Test
  void aWrongValueIsExplainedButNotRepeated() {
    var answer = get(LIST + "?%3Cscript%3E=1");

    assertThat(answer.body()).contains("Unknown query parameter").doesNotContain("script");
  }

  @Test
  void givesOneArticle() {
    reader.articles.add(TestNews.free(7, "Título inventado"));

    var article = Contract.check(ARTICLE, get("/api/v1/articles/7"));

    assertThat(article.path("id").asInt()).isEqualTo(7);
    assertThat(article.path("opensIn").asString()).isEqualTo("app");
    assertThat(article.propertyNames())
        .containsExactlyInAnyOrder(
            "id",
            "newspaper",
            "title",
            "url",
            "isPremium",
            "opensIn",
            "publishedAt",
            "firstSeenAt",
            "updatedAt",
            "clubs",
            "content");
    assertJson(
        article.path("content"),
        """
        [{"type": "paragraph", "text": "Um parágrafo inventado."},
         {"type": "subheading", "text": "Um subtítulo"},
         {"type": "quote", "text": "Uma citação"},
         {"type": "list", "ordered": true, "items": ["Primeiro", "Segundo"]}]
        """);
  }

  @Test
  void anArticleWithoutTextOpensAtTheNewspaper() {
    reader.articles.add(TestNews.bare(6));

    var article = Contract.check(ARTICLE, get("/api/v1/articles/6"));

    assertThat(article.path("opensIn").asString()).isEqualTo("newspaper");
    assertThat(article.has("content")).isTrue();
    assertThat(article.path("content").isNull()).isTrue();
  }

  @Test
  void anUnknownArticleIsNotFound() {
    var problem = Contract.check(ARTICLE, get("/api/v1/articles/" + Long.MAX_VALUE));

    assertThat(problem.path("status").asInt()).isEqualTo(404);
    assertThat(problem.path("detail").asString()).isEqualTo("There is no article with this id.");
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "abc", "1.0", "9223372036854775808", "7?x=1"})
  void refusesAWrongArticleId(String id) {
    reader.articles.add(TestNews.free(7, "Título inventado"));

    var problem = Contract.check(ARTICLE, get("/api/v1/articles/" + id));

    assertThat(problem.path("status").asInt()).isEqualTo(400);
  }

  @Test
  void aHiddenScriptStaysPlainText() {
    String title = "<script>alert('x')</script>\"</p>\u2028";
    reader.articles.add(TestNews.free(7, title));

    // A browser that opens the address directly asks for HTML.
    var list = send(request(LIST).header("Accept", "text/html"));
    var one = send(request("/api/v1/articles/7").header("Accept", "text/html"));

    assertThat(Contract.check(LIST, list).at("/articles/0/title").asString()).isEqualTo(title);
    assertThat(Contract.check(ARTICLE, one).path("title").asString()).isEqualTo(title);
    assertThat(list.headers().allValues("Content-Type")).containsExactly("application/json");
    assertThat(one.headers().allValues("Content-Type")).containsExactly("application/json");
  }

  @Test
  void listsClubs() {
    assertJson(
        Contract.check("/api/v1/clubs", get("/api/v1/clubs")),
        """
        {"clubs": [{"id": "benfica", "name": "Benfica"}, {"id": "porto", "name": "Porto"}]}
        """);
  }

  @Test
  void listsLeagues() {
    assertJson(
        Contract.check("/api/v1/leagues", get("/api/v1/leagues")),
        """
        {"leagues": [{"id": "primeira-liga", "name": "Primeira Liga", "clubs": [
          "academico-de-viseu", "alverca", "arouca", "benfica", "braga", "casa-pia", "estoril",
          "estrela-da-amadora", "famalicao", "gil-vicente", "maritimo", "moreirense", "nacional",
          "porto", "rio-ave", "santa-clara", "sporting", "vitoria-de-guimaraes"]}]}
        """);
  }

  @Test
  void listsWebsites() {
    reader.websites.add(new WebsiteStatus("abola", TestNews.SEEN, null, false));
    reader.websites.add(new WebsiteStatus("record", TestNews.SEEN, TestNews.PUBLISHED, true));

    assertJson(
        Contract.check("/api/v1/websites", get("/api/v1/websites")),
        """
        {"websites": [
          {"id": "abola", "lastCheckedAt": "2026-01-31T18:10:00.123456Z", "lastSuccessAt": null,
           "ok": false},
          {"id": "record", "lastCheckedAt": "2026-01-31T18:10:00.123456Z",
           "lastSuccessAt": "2026-01-31T18:05:00Z", "ok": true}]}
        """);
  }
}
