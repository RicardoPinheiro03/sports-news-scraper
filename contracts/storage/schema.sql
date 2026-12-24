-- The tables that the middleware writes and the PWA backend reads.
-- The middleware creates them with its own migrations. A test there checks that the result
-- is equal to this file. Private tables of the middleware are not listed here.
-- All times are UTC, in whole milliseconds, so that they sort the same as in Redis.

CREATE TABLE articles (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    newspaper      text NOT NULL,
    title_raw      text NOT NULL,
    title          text,                      -- clean title, null until the first cleaning
    section        text,
    is_premium     boolean,                   -- null when the website does not show it
    status         text NOT NULL DEFAULT 'raw' CHECK (status IN ('raw', 'clean', 'failed')),
    raw_text_key   text,
    clean_text_key text,                      -- null: the article has no text to show
    published_at   timestamptz(3),
    first_seen_at  timestamptz(3) NOT NULL,
    updated_at     timestamptz(3) NOT NULL,
    -- LEAST ignores null. A publish time in the future can't keep an article on top.
    sort_at        timestamptz(3) NOT NULL
                   GENERATED ALWAYS AS (LEAST(published_at, first_seen_at)) STORED
);

CREATE INDEX articles_newest ON articles (sort_at DESC, id DESC) WHERE title IS NOT NULL;
CREATE INDEX articles_newspaper_newest ON articles (newspaper, sort_at DESC) WHERE title IS NOT NULL;

CREATE TABLE article_links (
    url        text PRIMARY KEY,
    website    text NOT NULL,
    article_id bigint NOT NULL REFERENCES articles (id) ON DELETE CASCADE
);

CREATE INDEX article_links_article ON article_links (article_id);

CREATE TABLE clubs (
    id   text PRIMARY KEY,                    -- the tag, for example 'benfica'
    name text NOT NULL                        -- for example 'Benfica'
);

CREATE TABLE article_clubs (
    article_id bigint NOT NULL REFERENCES articles (id) ON DELETE CASCADE,
    club_id    text NOT NULL REFERENCES clubs (id),
    PRIMARY KEY (club_id, article_id)
);

CREATE INDEX article_clubs_article ON article_clubs (article_id);

CREATE TABLE checks (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    website    text NOT NULL,
    started_at timestamptz(3) NOT NULL,
    ended_at   timestamptz(3) NOT NULL,
    found      integer NOT NULL,
    new        integer NOT NULL,
    failed     integer NOT NULL,
    error      text,
    UNIQUE (website, started_at)
);

-- The articles that a user may see, with everything for the list. Read this view, not the table.
-- While a changed article waits for its cleaning, the view still shows the last clean version.
-- url is the address on the newspaper's own website when we have it, and otherwise on SAPO.
CREATE VIEW visible_articles AS
SELECT a.id, a.newspaper, a.title, l.url, l.website, a.section, a.is_premium,
       a.clean_text_key, a.published_at, a.first_seen_at, a.updated_at, a.sort_at,
       ARRAY(SELECT c.club_id FROM article_clubs c
             WHERE c.article_id = a.id ORDER BY c.club_id) AS clubs
FROM articles a
CROSS JOIN LATERAL (
    SELECT url, website FROM article_links
    WHERE article_id = a.id ORDER BY website = 'sapo', url LIMIT 1
) l
WHERE a.title IS NOT NULL;

-- "Last updated at" for each website.
CREATE VIEW website_status AS
SELECT website,
       max(ended_at) AS last_check_at,
       max(ended_at) FILTER (WHERE error IS NULL) AS last_success_at
FROM checks
GROUP BY website;
