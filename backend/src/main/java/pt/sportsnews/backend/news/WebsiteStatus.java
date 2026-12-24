package pt.sportsnews.backend.news;

import java.time.Instant;

/**
 * The last check of a website.
 *
 * @param lastSuccessAt null when no check had success
 * @param ok true when the last check had no error
 */
public record WebsiteStatus(String id, Instant lastCheckedAt, Instant lastSuccessAt, boolean ok) {}
