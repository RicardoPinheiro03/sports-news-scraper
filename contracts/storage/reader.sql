-- The read-only database user of the PWA backend. Run it once as the owner of the tables,
-- after the first start of the middleware. Set the password separately, never in Git.
DO $$ BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'news_reader') THEN
        CREATE ROLE news_reader LOGIN;
    END IF;
END $$;
ALTER ROLE news_reader SET default_transaction_read_only = on;
GRANT USAGE ON SCHEMA public TO news_reader;
GRANT SELECT ON articles, article_links, clubs, article_clubs, checks,
    visible_articles, website_status TO news_reader;
