package pt.sportsnews.backend.web;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The limits of the live stream.
 *
 * @param heartbeat send a comment after this time without an event, to find clients that are gone
 * @param queueSize events that wait for one client, before it counts as too slow
 */
@Validated
@ConfigurationProperties("app.live")
record LiveSettings(
    @NotNull @DurationMin(millis = 1) Duration heartbeat,
    @NotNull @DurationMin(millis = 1) Duration maxDuration,
    @Min(1) int maxStreams,
    @Min(1) int maxStreamsPerUser,
    @Min(1) int queueSize) {}
