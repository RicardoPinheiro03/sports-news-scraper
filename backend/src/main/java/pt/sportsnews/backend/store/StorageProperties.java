package pt.sportsnews.backend.store;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/** The article storage (S3). */
@Validated
@ConfigurationProperties("app.storage")
record StorageProperties(
    @NotNull URI endpoint,
    @NotBlank String region,
    @NotBlank String bucket,
    @DefaultValue("") String accessKey,
    @DefaultValue("") String secretKey,
    @NotNull @DefaultValue("2MB") DataSize maxObjectSize) {

  /** Keeps the secret key out of logs. */
  @Override
  public String toString() {
    return "StorageProperties[" + endpoint + ", " + bucket + "]";
  }
}
