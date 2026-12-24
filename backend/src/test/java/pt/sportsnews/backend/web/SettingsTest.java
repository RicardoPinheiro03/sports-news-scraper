package pt.sportsnews.backend.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SettingsTest {

  @EnableConfigurationProperties({LeagueSettings.class, LiveSettings.class})
  static class Settings {}

  /** Starts with the real application.yaml. */
  private final ApplicationContextRunner app =
      new ApplicationContextRunner()
          .withInitializer(new ConfigDataApplicationContextInitializer())
          .withUserConfiguration(Settings.class);

  @Test
  void theRealSettingsAreValid() {
    app.run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context.getBean(LeagueSettings.class).find("primeira-liga")).isPresent();
      assertThat(context.getBean(LeagueSettings.class).find("other")).isEmpty();
      assertThat(context.getBean(LiveSettings.class))
          .isEqualTo(
              new LiveSettings(Duration.ofSeconds(20), Duration.ofMinutes(30), 1000, 10, 100));
    });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "app.leagues=",
        "app.leagues[0].id=Primeira Liga|app.leagues[0].name=x|app.leagues[0].clubs=porto",
        "app.leagues[0].name=x|app.leagues[0].clubs=porto",
        "app.leagues[0].id=x|app.leagues[0].name= |app.leagues[0].clubs=porto",
        "app.leagues[0].id=x|app.leagues[0].name=x",
        "app.leagues[0].id=x|app.leagues[0].name=x|app.leagues[0].clubs=FC Porto",
        "app.leagues[0].id=x|app.leagues[0].name=x|app.leagues[0].clubs=porto,porto",
        "app.leagues[0].id=x|app.leagues[0].name=x|app.leagues[0].clubs=porto"
            + "|app.leagues[1].id=x|app.leagues[1].name=y|app.leagues[1].clubs=porto",
        "app.live.heartbeat=0s",
        "app.live.max-duration=-1s",
        "app.live.max-streams=0",
        "app.live.max-streams-per-user=0",
        "app.live.queue-size=0",
      })
  void theAppDoesNotStartWithWrongSettings(String settings) {
    app.withPropertyValues(settings.split("\\|"))
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("Binding validation errors"));
  }
}
