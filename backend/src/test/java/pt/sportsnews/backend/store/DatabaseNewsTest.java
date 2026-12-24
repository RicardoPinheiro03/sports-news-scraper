package pt.sportsnews.backend.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pt.sportsnews.backend.store.TestArticle.NOON;
import static pt.sportsnews.backend.store.TestArticle.article;
import static pt.sportsnews.backend.store.TestStores.OWNER;
import static pt.sportsnews.backend.store.TestStores.saveInDatabase;

import java.nio.charset.StandardCharsets;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import pt.sportsnews.backend.news.Article;
import pt.sportsnews.backend.news.ArticleFilter;
import pt.sportsnews.backend.news.ArticlePage;
import pt.sportsnews.backend.news.ArticlePart.ItemList;
import pt.sportsnews.backend.news.ArticlePart.Paragraph;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.Club;
import pt.sportsnews.backend.news.NewsUnavailableException;
import pt.sportsnews.backend.news.Position;
import pt.sportsnews.backend.news.WebsiteStatus;

class DatabaseNewsTest {

  private final Links links = new Links(List.of("abola.pt"));
  private TestS3 s3;
  private DatabaseNews news;

  @BeforeEach
  void start() throws Exception {
    TestStores.clear();
    s3 = new TestS3();
    news =
        new DatabaseNews(JdbcClient.create(TestStores.readerDatabase()), s3.reader(10_000), links);
  }

  @AfterEach
  void stop() {
    s3.close();
  }

  private List<Long> ids(ArticleFilter filter) {
    return ids(news.list(filter, null, 100));
  }

  private static List<Long> ids(ArticlePage page) {
    return page.articles().stream().map(ArticleSummary::id).toList();
  }

  private static ArticleFilter clubs(List<Set<String>> groups) {
    return new ArticleFilter(groups, null, List.of(), null, null);
  }

  private static ArticleFilter words(String... words) {
    return new ArticleFilter(List.of(), null, List.of(words), null, null);
  }

  @Test
  void readsAllFields() {
    var full = article(1, 0, "porto", "benfica");
    var empty = article(2, 5).premium(null).withPublishedAt(null);
    saveInDatabase(full, empty);

    assertThat(news.list(ArticleFilter.ALL, null, 10))
        .isEqualTo(new ArticlePage(List.of(full.summary(), empty.summary()), null));
    assertThat(full.summary().clubs()).containsExactly("benfica", "porto");
  }

  @Test
  void anEmptyDatabaseGivesAnEmptyPage() {
    assertThat(news.list(ArticleFilter.ALL, null, 10)).isEqualTo(new ArticlePage(List.of(), null));
  }

  @Test
  void pagesDoNotSkipOrRepeatArticlesWithTheSameTime() {
    saveInDatabase(
        article(1, 0),
        article(9, 1),
        article(10, 1),
        article(11, 1),
        article(12, 1),
        article(2, 2));

    List<List<Long>> pages = new ArrayList<>();
    Position next = null;
    do {
      ArticlePage page = news.list(ArticleFilter.ALL, next, 2);
      pages.add(ids(page));
      next = page.next();
    } while (next != null);

    assertThat(pages).containsExactly(List.of(1L, 12L), List.of(11L, 10L), List.of(9L, 2L));
  }

  @Test
  void aPublishTimeInTheFutureDoesNotKeepAnArticleOnTop() {
    var future = article(1, 10).withPublishedAt(NOON.plusSeconds(86_400));
    saveInDatabase(future, article(2, 5));

    assertThat(ids(ArticleFilter.ALL)).containsExactly(2L, 1L);
    assertThat(news.summary(1).orElseThrow().sortTime()).isEqualTo(future.firstSeenAt());
  }

  @Test
  void anArticleMustHaveAClubOfEachGroup() {
    saveInDatabase(
        article(1, 1, "benfica"),
        article(2, 2, "porto"),
        article(3, 3, "benfica", "porto"),
        article(4, 4, "benfica", "sporting"),
        article(5, 5));

    assertThat(ids(clubs(List.of(Set.of("benfica"))))).containsExactly(1L, 3L, 4L);
    assertThat(ids(clubs(List.of(Set.of("benfica", "porto"))))).containsExactly(1L, 2L, 3L, 4L);
    assertThat(ids(clubs(List.of(Set.of("benfica"), Set.of("porto", "sporting")))))
        .containsExactly(3L, 4L);
    assertThat(ids(clubs(List.of(Set.of("unknown"))))).isEmpty();
    assertThat(ids(clubs(List.of(Set.of("x') OR true --"))))).isEmpty();
  }

  @Test
  void filtersByNewspaper() {
    saveInDatabase(article(1, 1), article(2, 2).withNewspaper("Record"));

    assertThat(ids(new ArticleFilter(List.of(), "Record", List.of(), null, null)))
        .containsExactly(2L);
  }

  @ParameterizedTest
  @CsvSource({
    "campeao, true",
    "CAMPEÃO, true",
    "Águia, true",
    "aguia, true",
    "'cao', true",
    "100%, true",
    "a_b, true",
    "c\\d, true",
    "derrota, false",
    "1%0, false",
    "aXb, false"
  })
  void findsWordsWithoutCaseAndAccents(String word, boolean found) {
    saveInDatabase(article(1, 0).withTitle("ÁGUIA é Campeão: 100% a_b c\\d açcao"));

    assertThat(ids(words(word))).hasSize(found ? 1 : 0);
  }

  @Test
  void findsAccentsThatAreSavedAsSeparateCharacters() {
    saveInDatabase(article(1, 0).withTitle("Campea\u0303o"));

    assertThat(ids(words("campeão"))).containsExactly(1L);
  }

  @Test
  void theTitleMustHaveEveryWord() {
    saveInDatabase(
        article(1, 1).withTitle("Um golo tardio"), article(2, 2).withTitle("Um golo cedo"));

    assertThat(ids(words("tardio", "golo"))).containsExactly(1L);
  }

  @Test
  void theFirstTimeIsIncludedAndTheLastIsNot() {
    saveInDatabase(article(1, 0), article(2, 1), article(3, 2), article(4, 3));

    var filter = new ArticleFilter(List.of(), null, List.of(), NOON.minusSeconds(120), NOON);
    assertThat(ids(filter)).containsExactly(2L, 3L);
  }

  @Test
  void combinesAllFiltersWithAPosition() {
    saveInDatabase(article(1, 1, "porto"), article(2, 2, "porto"), article(3, 3, "porto"));

    var filter =
        new ArticleFilter(
            List.of(Set.of("porto")), "A Bola", List.of("titulo"), NOON.minusSeconds(600), NOON);
    assertThat(ids(news.list(filter, article(1, 1).position(), 1))).containsExactly(2L);
  }

  @Test
  void leavesOutABadLinkButStillGoesOn() {
    saveInDatabase(article(1, 1), article(2, 2).withUrl("https://example.com/x"), article(3, 3));

    ArticlePage first = news.list(ArticleFilter.ALL, null, 2);
    assertThat(ids(first)).containsExactly(1L);
    assertThat(first.next()).isEqualTo(article(2, 2).position());
    assertThat(ids(news.list(ArticleFilter.ALL, first.next(), 2))).containsExactly(3L);
    assertThat(news.find(2)).isEmpty();
  }

  @Test
  void findsAnArticleWithItsText() {
    saveInDatabase(article(1, 0));
    String json = TestArticle.json(Map.of("version", 1, "blocks", TestArticle.BLOCKS));
    s3.objects.put(
        "/articles/" + TestArticle.TEXT_KEY,
        Contracts.checked(Contracts.CLEAN_TEXT, json).getBytes(StandardCharsets.UTF_8));

    assertThat(news.find(1))
        .contains(
            new Article(
                article(1, 0).summary(),
                List.of(
                    new Paragraph("Um parágrafo inventado."),
                    new ItemList(true, List.of("um", "dois")))));
  }

  @Test
  void findsAnArticleWithoutText() {
    var premium = article(1, 0).premium(true);
    saveInDatabase(premium);

    assertThat(news.find(1)).contains(new Article(premium.summary(), null));
    assertThat(s3.requests).isEmpty();
  }

  @Test
  void doesNotHideAMissingText() {
    saveInDatabase(article(1, 0));

    assertThatThrownBy(() -> news.find(1)).isInstanceOf(NewsUnavailableException.class);
  }

  @Test
  void anUnknownArticleIsEmpty() {
    assertThat(news.find(404)).isEmpty();
    assertThat(news.summary(404)).isEmpty();
  }

  @Test
  void sortsClubsAsInPortuguese() {
    OWNER.sql("INSERT INTO clubs VALUES ('academica', 'Académica'), ('evora', 'Évora')").update();

    assertThat(news.clubs())
        .extracting(Club::name)
        .containsExactly("Académica", "Benfica", "Évora", "Porto", "Sporting");
  }

  @Test
  void showsTheLastCheckOfEachWebsite() {
    check("record", "2026-01-02T10:00:00Z", null);
    check("record", "2026-01-02T11:00:00Z", "timeout");
    check("abola", "2026-01-02T10:00:00Z", "timeout");
    check("abola", "2026-01-02T11:00:00Z", null);
    check("ojogo", "2026-01-02T11:00:00Z", "timeout");

    Instant ten = Instant.parse("2026-01-02T10:00:00Z");
    Instant eleven = Instant.parse("2026-01-02T11:00:00Z");
    assertThat(news.websites())
        .containsExactly(
            new WebsiteStatus("abola", eleven, eleven, true),
            new WebsiteStatus("ojogo", eleven, null, false),
            new WebsiteStatus("record", eleven, ten, false));
  }

  private static void check(String website, String time, String error) {
    OWNER
        .sql(
            """
            INSERT INTO checks (website, started_at, ended_at, found, new, failed, error)
            VALUES (:website, :time, :time, 0, 0, 0, :error)
            """)
        .param("website", website)
        .param("time", OffsetDateTime.parse(time))
        .param("error", error, Types.VARCHAR)
        .update();
  }

  @Test
  void theUserOfTheAppCanNotWrite() {
    var reader = JdbcClient.create(TestStores.readerDatabase());

    assertThatThrownBy(() -> reader.sql("DELETE FROM clubs").update())
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void reportsADatabaseThatIsDown() {
    var broken =
        new DatabaseNews(JdbcClient.create(TestStores.brokenDatabase()), s3.reader(10_000), links);

    assertThatThrownBy(() -> broken.list(ArticleFilter.ALL, null, 10))
        .isInstanceOf(NewsUnavailableException.class);
    assertThatThrownBy(() -> broken.find(1)).isInstanceOf(NewsUnavailableException.class);
    assertThatThrownBy(broken::clubs).isInstanceOf(NewsUnavailableException.class);
    assertThatThrownBy(broken::websites).isInstanceOf(NewsUnavailableException.class);
  }
}
