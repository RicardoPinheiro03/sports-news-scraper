package pt.sportsnews.backend.store;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Which websites an article may link to.
 *
 * @param allowedHosts in small letters. Their subdomains are allowed too
 */
@Validated
@ConfigurationProperties("app.links")
record LinkProperties(@NotEmpty List<@NotBlank String> allowedHosts) {}
