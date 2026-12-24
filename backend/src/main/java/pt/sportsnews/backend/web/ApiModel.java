package pt.sportsnews.backend.web;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.time.Instant;
import java.util.List;
import pt.sportsnews.backend.news.Article;
import pt.sportsnews.backend.news.ArticlePage;
import pt.sportsnews.backend.news.ArticlePart;
import pt.sportsnews.backend.news.ArticleSummary;
import pt.sportsnews.backend.news.Club;
import pt.sportsnews.backend.news.WebsiteStatus;

/** The JSON answers, exactly as in {@code contracts/api/openapi.yaml}. */
final class ApiModel {

  private ApiModel() {}

  record SummaryJson(
      long id,
      String newspaper,
      String title,
      String url,
      Boolean isPremium,
      String opensIn,
      Instant publishedAt,
      Instant firstSeenAt,
      Instant updatedAt,
      List<String> clubs) {

    static SummaryJson of(ArticleSummary article) {
      return new SummaryJson(
          article.id(),
          article.newspaper(),
          article.title(),
          article.url().toASCIIString(),
          article.isPremium(),
          article.hasText() ? "app" : "newspaper",
          article.publishedAt(),
          article.firstSeenAt(),
          article.updatedAt(),
          article.clubs());
    }
  }

  record PageJson(List<SummaryJson> articles, String nextCursor) {

    static PageJson of(ArticlePage page) {
      return new PageJson(
          page.articles().stream().map(SummaryJson::of).toList(),
          page.next() == null ? null : Cursor.write(page.next()));
    }
  }

  record ArticleJson(@JsonUnwrapped SummaryJson summary, List<PartJson> content) {

    static ArticleJson of(Article article) {
      return new ArticleJson(
          SummaryJson.of(article.summary()),
          article.content() == null ? null : article.content().stream().map(PartJson::of).toList());
    }
  }

  sealed interface PartJson {

    static PartJson of(ArticlePart part) {
      return switch (part) {
        case ArticlePart.Paragraph(String text) -> new TextJson("paragraph", text);
        case ArticlePart.Subheading(String text) -> new TextJson("subheading", text);
        case ArticlePart.Quote(String text) -> new TextJson("quote", text);
        case ArticlePart.ItemList(boolean ordered, List<String> items) ->
            new ListJson("list", ordered, items);
      };
    }
  }

  record TextJson(String type, String text) implements PartJson {}

  record ListJson(String type, boolean ordered, List<String> items) implements PartJson {}

  record ClubsJson(List<ClubJson> clubs) {

    static ClubsJson of(List<Club> clubs) {
      return new ClubsJson(
          clubs.stream().map(club -> new ClubJson(club.id(), club.name())).toList());
    }
  }

  record ClubJson(String id, String name) {}

  record LeaguesJson(List<LeagueJson> leagues) {

    static LeaguesJson of(LeagueSettings settings) {
      return new LeaguesJson(
          settings.leagues().stream()
              .map(league -> new LeagueJson(league.id(), league.name(), league.clubs()))
              .toList());
    }
  }

  record LeagueJson(String id, String name, List<String> clubs) {}

  record WebsitesJson(List<WebsiteJson> websites) {

    static WebsitesJson of(List<WebsiteStatus> websites) {
      return new WebsitesJson(
          websites.stream()
              .map(site ->
                  new WebsiteJson(site.id(), site.lastCheckedAt(), site.lastSuccessAt(), site.ok()))
              .toList());
    }
  }

  record WebsiteJson(String id, Instant lastCheckedAt, Instant lastSuccessAt, boolean ok) {}

  record RemovedJson(long id) {}
}
