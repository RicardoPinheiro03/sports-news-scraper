package pt.sportsnews.backend.security;

import java.time.Clock;
import java.util.Map;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Only the security part of the backend, with a small API behind it. */
@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties(SecurityProperties.class)
@Import({
  SecurityConfiguration.class,
  SessionConfiguration.class,
  UnavailableFilter.class,
  AccountController.class,
  TestApp.Api.class
})
class TestApp {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @TestComponent
  @RestController
  static class Api {

    @GetMapping("/api/v1/test")
    Map<String, String> read() {
      return Map.of("news", "yes");
    }

    @PostMapping("/api/v1/test")
    Map<String, String> change() {
      return Map.of("changed", "yes");
    }

    @GetMapping(path = "/api/v1/test/live", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter live() {
      SseEmitter events = new SseEmitter();
      Thread.startVirtualThread(() -> {
        try {
          Thread.sleep(50);
          events.send("hello");
          events.complete();
        } catch (Exception e) {
          events.completeWithError(e);
        }
      });
      return events;
    }
  }
}
