package pt.sportsnews.backend.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Optional;
import org.hibernate.validator.constraints.UniqueElements;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** The leagues that work as a filter. */
@Validated
@ConfigurationProperties("app")
record LeagueSettings(@NotEmpty List<@Valid League> leagues) {

  static final String ID_PATTERN = "[a-z0-9]+(-[a-z0-9]+)*";
  static final int MAX_ID_LENGTH = 60;

  record League(
      @NotNull @Pattern(regexp = ID_PATTERN) @Size(max = MAX_ID_LENGTH) String id,
      @NotBlank String name,
      @NotEmpty @UniqueElements
          List<@NotNull @Pattern(regexp = ID_PATTERN) @Size(max = MAX_ID_LENGTH) String> clubs) {}

  @AssertTrue(message = "two leagues have the same id")
  boolean isEachIdUnique() {
    return leagues == null || leagues.stream().map(League::id).distinct().count() == leagues.size();
  }

  Optional<League> find(String id) {
    return leagues.stream().filter(league -> league.id().equals(id)).findFirst();
  }
}
