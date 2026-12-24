package pt.sportsnews.backend.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import pt.sportsnews.backend.news.NewsReader;
import pt.sportsnews.backend.web.ApiModel.ArticleJson;
import pt.sportsnews.backend.web.ApiModel.ClubsJson;
import pt.sportsnews.backend.web.ApiModel.LeaguesJson;
import pt.sportsnews.backend.web.ApiModel.PageJson;
import pt.sportsnews.backend.web.ApiModel.WebsitesJson;

@RestController
@RequestMapping("/api/v1")
class NewsController {

  private final NewsReader reader;
  private final ArticleRequests requests;
  private final LeagueSettings leagues;

  NewsController(NewsReader reader, ArticleRequests requests, LeagueSettings leagues) {
    this.reader = reader;
    this.requests = requests;
    this.leagues = leagues;
  }

  @GetMapping("/articles")
  PageJson articles(HttpServletRequest request) {
    var wanted = requests.list(request);
    return PageJson.of(reader.list(wanted.filter(), wanted.after(), wanted.limit()));
  }

  @GetMapping("/articles/{id}")
  ArticleJson article(HttpServletRequest request, @PathVariable("id") String id) {
    return reader
        .find(requests.articleId(request, id))
        .map(ArticleJson::of)
        .orElseThrow(
            () -> new ApiException(HttpStatus.NOT_FOUND, "There is no article with this id."));
  }

  @GetMapping("/clubs")
  ClubsJson clubs() {
    return ClubsJson.of(reader.clubs());
  }

  @GetMapping("/leagues")
  LeaguesJson leagues() {
    return LeaguesJson.of(leagues);
  }

  @GetMapping("/websites")
  WebsitesJson websites() {
    return WebsitesJson.of(reader.websites());
  }
}
