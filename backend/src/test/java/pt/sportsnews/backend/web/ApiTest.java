package pt.sportsnews.backend.web;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import pt.sportsnews.backend.news.Club;
import pt.sportsnews.backend.news.FakeNewsReader;

/** Sends real requests to the web part, on a real port. */
@SpringBootTest(classes = WebTestApp.class, webEnvironment = WebEnvironment.RANDOM_PORT)
abstract class ApiTest {

  private static final HttpClient CLIENT = HttpClient.newHttpClient();

  @Autowired FakeNewsReader reader;
  @LocalServerPort int port;

  @BeforeEach
  void startWithTwoClubs() {
    reader.clear();
    reader.clubs.add(new Club("benfica", "Benfica"));
    reader.clubs.add(new Club("porto", "Porto"));
  }

  HttpResponse<String> get(String address) {
    return send(request(address));
  }

  HttpRequest.Builder request(String address) {
    return HttpRequest.newBuilder(URI.create("http://localhost:" + port + address))
        .timeout(Duration.ofSeconds(20));
  }

  static HttpResponse<String> send(HttpRequest.Builder request) {
    try {
      return CLIENT.send(request.build(), BodyHandlers.ofString());
    } catch (IOException e) {
      throw new AssertionError(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }
}
