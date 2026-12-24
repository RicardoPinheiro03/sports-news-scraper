package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.TestPropertySource;
import pt.sportsnews.backend.news.FakeLiveNews;
import pt.sportsnews.backend.news.LiveNews.Event;
import pt.sportsnews.backend.news.NewsUnavailableException;
import pt.sportsnews.backend.news.TestNews;
import tools.jackson.databind.JsonNode;

@Timeout(60)
@TestPropertySource(
    properties = {
      "app.live.heartbeat=200ms",
      "app.live.max-streams=3",
      "app.live.max-streams-per-user=2",
      "server.tomcat.connection-timeout=2s"
    })
class LiveControllerTest extends ApiTest {

  private static final String LIVE = "/api/v1/articles/live";

  @Autowired FakeLiveNews news;

  private final List<Client> clients = new ArrayList<>();

  /** One open stream, as a browser sees it. */
  private static final class Client implements AutoCloseable {

    private final HttpClient http = HttpClient.newHttpClient();
    private final HttpResponse<InputStream> answer;
    private final BufferedReader reader;

    Client(HttpRequest request) throws IOException, InterruptedException {
      answer = http.send(request, BodyHandlers.ofInputStream());
      reader = new BufferedReader(new InputStreamReader(answer.body(), StandardCharsets.UTF_8));
    }

    /** The next block of lines, or null at the end of the stream. */
    String block() throws IOException {
      var lines = new ArrayList<String>();
      for (String line = reader.readLine(); line != null; line = reader.readLine()) {
        if (line.isEmpty()) {
          return String.join("\n", lines);
        }
        lines.add(line);
      }
      return null;
    }

    /** The next event, without the heartbeats. */
    String event() throws IOException {
      String block = block();
      while (":".equals(block)) {
        block = block();
      }
      return block;
    }

    @Override
    public void close() {
      http.shutdownNow();
    }
  }

  private Client open(String user) throws IOException, InterruptedException {
    var client =
        new Client(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + LIVE))
                .header("Accept", "text/event-stream")
                .header(WebTestApp.USER_HEADER, user)
                .build());
    clients.add(client);
    return client;
  }

  private void awaitListeners(int count) {
    await().atMost(Duration.ofSeconds(15)).until(() -> news.listeners() == count);
  }

  @BeforeEach
  void startWithoutListeners() {
    news.failure = null;
    awaitListeners(0);
  }

  @AfterEach
  void closeAll() {
    clients.forEach(Client::close);
    awaitListeners(0);
  }

  @Test
  void sendsEveryKindOfEvent() throws Exception {
    Client client = open("ana");

    assertThat(client.answer.statusCode()).isEqualTo(200);
    assertThat(client.answer.headers().allValues("Content-Type"))
        .singleElement()
        .asString()
        .startsWith("text/event-stream");
    assertThat(client.answer.headers().allValues("Cache-Control")).containsExactly("no-store");
    assertThat(client.answer.headers().allValues("X-Accel-Buffering")).containsExactly("no");
    assertThat(client.event()).isEqualTo("event: ready\ndata: {}");

    news.send(new Event.New(TestNews.free(7, "Título\n\ndata: <script>").summary()));
    news.send(new Event.Changed(TestNews.bare(6).summary()));
    news.send(new Event.Removed(42));
    news.send(new Event.Reset());

    assertThat(article(client.event(), "new").path("title").asString())
        .isEqualTo("Título\n\ndata: <script>");
    assertThat(article(client.event(), "changed").path("publishedAt").isNull()).isTrue();
    assertThat(client.event()).isEqualTo("event: removed\ndata: {\"id\":42}");
    assertThat(client.event()).isEqualTo("event: ready\ndata: {}");
  }

  private static JsonNode article(String event, String name) {
    String start = "event: " + name + "\ndata: ";
    assertThat(event).startsWith(start);
    return Contract.checkSchema("ArticleSummary", event.substring(start.length()));
  }

  @Test
  void sendsHeartbeats() throws Exception {
    Client client = open("ana");

    assertThat(client.block()).startsWith("event: ready");
    assertThat(client.block()).isEqualTo(":");
    assertThat(client.block()).isEqualTo(":");
  }

  @Test
  void closesTheSubscriptionWhenTheClientGoesAway() throws Exception {
    Client client = open("ana");
    awaitListeners(1);

    client.close();

    awaitListeners(0);
  }

  @Test
  void limitsTheStreamsOfOneUserAndOfAll() throws Exception {
    Client first = open("ana");
    open("ana");
    assertUnavailable(send(request(LIVE).header(WebTestApp.USER_HEADER, "ana")));

    open("rui");
    assertUnavailable(send(request(LIVE).header(WebTestApp.USER_HEADER, "eva")));
    assertThat(news.listeners()).isEqualTo(3);

    first.close();
    awaitListeners(2);
    assertThat(open("ana").event()).startsWith("event: ready");
  }

  @Test
  void noLiveNewsGives503AndKeepsNoStream() {
    news.failure = new NewsUnavailableException("SECRET", null);

    for (int i = 0; i < 4; i++) {
      var answer = send(request(LIVE).header("Accept", "text/event-stream"));
      assertUnavailable(answer);
      assertThat(answer.body()).contains("The news cannot be read now").doesNotContain("SECRET");
    }
  }

  private static void assertUnavailable(HttpResponse<String> answer) {
    assertThat(answer.statusCode()).isEqualTo(503);
    assertThat(answer.headers().firstValue("Retry-After")).isPresent();
    Contract.check(LIVE, answer);
  }

  @Test
  void aHeadRequestDoesNotOpenAStream() {
    var answer = send(request(LIVE).method("HEAD", HttpRequest.BodyPublishers.noBody()));

    assertThat(answer.statusCode()).isEqualTo(405);
    assertThat(news.listeners()).isZero();
  }

  @Test
  void disconnectsAClientThatDoesNotRead() throws Exception {
    try (var socket = new Socket()) {
      socket.setReceiveBufferSize(4096);
      socket.connect(new InetSocketAddress("localhost", port));
      socket
          .getOutputStream()
          .write(
              ("GET " + LIVE + " HTTP/1.1\r\nHost: localhost\r\n\r\n")
                  .getBytes(StandardCharsets.US_ASCII));
      awaitListeners(1);

      var event = new Event.New(TestNews.free(7, "x".repeat(100_000)).summary());
      for (int i = 0; i < 1000; i++) {
        news.send(event);
      }

      awaitListeners(0);
    }
  }

  @Test
  void endsOpenStreamsWhenTheServerStops() throws Exception {
    var app =
        (ServletWebServerApplicationContext)
            SpringApplication.run(WebTestApp.class, "--server.port=0");
    int appPort = app.getWebServer().getPort();
    try (app;
        var client =
            new Client(
                HttpRequest.newBuilder(URI.create("http://localhost:" + appPort + LIVE)).build())) {
      assertThat(client.event()).startsWith("event: ready");
      var liveController = app.getBean(LiveController.class);

      long start = System.nanoTime();
      app.close();

      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
      assertThat(client.event()).as("a clean end").isNull();
      assertThat(liveController.isRunning()).isFalse();
      assertThatThrownBy(
              () -> liveController.live(HttpMethod.GET, null, new MockHttpServletRequest(), null))
          .isInstanceOf(ApiException.class)
          .hasMessageContaining("stopping");
    }
  }
}
