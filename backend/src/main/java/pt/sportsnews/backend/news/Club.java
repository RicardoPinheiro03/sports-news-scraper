package pt.sportsnews.backend.news;

/** A club. The id is the tag that the scraper uses, such as {@code benfica}. */
public record Club(String id, String name) {}
