package pt.sportsnews.backend.news;

import java.time.Instant;

/** A place in the list of news, which goes from new to old and then from high to low id. */
public record Position(Instant time, long id) {}
