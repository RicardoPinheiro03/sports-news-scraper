package store

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// RawTextKey gives the storage key of the raw text that we have for an address. The key is
// nil for an article without text. found is false for an unknown address.
func (s *Store) RawTextKey(ctx context.Context, url string) (key *string, found bool, err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	err = s.pool.QueryRow(ctx, `
		SELECT a.raw_text_key FROM article_links l JOIN articles a ON a.id = l.article_id
		WHERE l.url = $1`, url).Scan(&key)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, false, nil
	}
	if err != nil {
		return nil, false, wrap("read the raw text key", err)
	}
	return key, true, nil
}

// SaveRaw saves an article that the scraper read. rawKey points to its text, which must
// already be in the article storage. The same message can be saved again without harm.
func (s *Store) SaveRaw(ctx context.Context, a news.Raw, rawKey *string) (_ news.SaveResult, err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	var res news.SaveResult
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		if err := lock(ctx, tx, lockURL, a.URL); err != nil {
			return err
		}
		old, err := lockByURL(ctx, tx, a.URL)
		if err != nil {
			return err
		}
		if old == nil {
			res.NeedsCleaning = true
			res.ID, err = insertArticle(ctx, tx, a, rawKey)
			return err
		}
		res.ID = old.id
		added, err := addClubs(ctx, tx, old.id, a.Tags)
		if err != nil {
			return err
		}
		changed, hidden, err := replaceArticle(ctx, tx, old, a, rawKey)
		res.NeedsCleaning = changed
		res.Announce = old.visible && (added || hidden)
		return err
	})
	if err != nil {
		return news.SaveResult{}, wrap("save the article", err)
	}
	return res, nil
}

// savedArticle is what SaveRaw compares with a new message.
type savedArticle struct {
	id         int64
	titleRaw   string
	isPremium  *bool
	rawTextKey *string
	updatedAt  time.Time
	visible    bool
}

// lockByURL finds the article of an address and locks its row. It gives nil for an unknown
// address.
func lockByURL(ctx context.Context, tx pgx.Tx, url string) (*savedArticle, error) {
	for {
		var a savedArticle
		err := tx.QueryRow(ctx, `SELECT article_id FROM article_links WHERE url = $1`, url).Scan(&a.id)
		if errors.Is(err, pgx.ErrNoRows) {
			return nil, nil
		}
		if err != nil {
			return nil, err
		}
		err = tx.QueryRow(ctx, `
			SELECT title_raw, is_premium, raw_text_key, updated_at, title IS NOT NULL
			FROM articles WHERE id = $1 FOR UPDATE`, a.id).
			Scan(&a.titleRaw, &a.isPremium, &a.rawTextKey, &a.updatedAt, &a.visible)
		if errors.Is(err, pgx.ErrNoRows) {
			// CompleteJob joined it with another article just now. The address already
			// points to that one.
			continue
		}
		if err != nil {
			return nil, err
		}
		return &a, nil
	}
}

func insertArticle(ctx context.Context, tx pgx.Tx, a news.Raw, rawKey *string) (int64, error) {
	var id int64
	seen := millis(a.SeenAt)
	err := tx.QueryRow(ctx, `
		INSERT INTO articles (newspaper, title_raw, section, is_premium, raw_text_key,
		                      published_at, first_seen_at, updated_at)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $7) RETURNING id`,
		a.Newspaper, a.Title, a.Section, a.IsPremium, rawKey, millisOrNil(a.PublishedAt), seen).Scan(&id)
	if err != nil {
		return 0, err
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO article_links (url, website, article_id) VALUES ($1, $2, $3)`,
		a.URL, a.Website, id); err != nil {
		return 0, err
	}
	if _, err := addClubs(ctx, tx, id, a.Tags); err != nil {
		return 0, err
	}
	return id, newJob(ctx, tx, id)
}

// replaceArticle takes the new version when it is really new. The clean title and text stay
// until the cleaning is done, so users still see the old version. But when the new version is
// not free, the old clean text goes at once, because users must not read it any more. hidden is
// true in that case. A free version without a text is a mistake, so the old clean text stays.
func replaceArticle(ctx context.Context, tx pgx.Tx, old *savedArticle, a news.Raw, rawKey *string) (changed, hidden bool, err error) {
	seen := millis(a.SeenAt)
	if seen.Before(old.updatedAt) {
		return false, false, nil
	}
	if old.titleRaw == a.Title && same(old.rawTextKey, rawKey) && same(old.isPremium, a.IsPremium) {
		return false, false, nil
	}
	if a.Website == news.Backup {
		var ownLink bool
		if err := tx.QueryRow(ctx, `
			SELECT EXISTS (SELECT FROM article_links WHERE article_id = $1 AND website <> $2)`,
			old.id, news.Backup).Scan(&ownLink); err != nil {
			return false, false, err
		}
		if ownLink {
			return false, false, nil
		}
	}
	hidden = a.IsPremium == nil || *a.IsPremium
	if _, err := tx.Exec(ctx, `
		UPDATE articles SET title_raw = $2, section = $3, is_premium = $4, published_at = $5,
		                    raw_text_key = $6, updated_at = $7, status = 'raw',
		                    clean_text_key = CASE WHEN $8 THEN NULL ELSE clean_text_key END
		WHERE id = $1`,
		old.id, a.Title, a.Section, a.IsPremium, millisOrNil(a.PublishedAt), rawKey, seen, hidden); err != nil {
		return false, false, err
	}
	return true, hidden, newJob(ctx, tx, old.id)
}

// addClubs connects the clubs that are missing, and says if there was one.
func addClubs(ctx context.Context, tx pgx.Tx, id int64, tags []string) (bool, error) {
	// Always in the same order, so that two transactions can't wait for each other.
	if _, err := tx.Exec(ctx, `
		INSERT INTO clubs (id, name) SELECT t, t FROM unnest($1::text[]) t ORDER BY t
		ON CONFLICT DO NOTHING`, tags); err != nil {
		return false, err
	}
	tag, err := tx.Exec(ctx, `
		INSERT INTO article_clubs (article_id, club_id) SELECT $1, t FROM unnest($2::text[]) t
		ON CONFLICT DO NOTHING`, id, tags)
	return tag.RowsAffected() > 0, err
}

// newJob asks for a cleaning. An older job of the article gets a new token, so the answer
// to it is not saved any more.
func newJob(ctx context.Context, tx pgx.Tx, id int64) error {
	_, err := tx.Exec(ctx, `
		INSERT INTO cleaning_jobs (article_id) VALUES ($1)
		ON CONFLICT (article_id) DO UPDATE
		SET token = EXCLUDED.token, attempts = 0, deferrals = 0,
		    next_at = EXCLUDED.next_at, last_error = NULL`, id)
	return err
}

// SaveCheck saves the report of one check. A repeated report changes nothing.
func (s *Store) SaveCheck(ctx context.Context, c news.Check) (err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	// The numbers go to the database as bigint. So a number that is too large is an error
	// of the database, which wrap knows, and not one of the driver.
	_, err = s.pool.Exec(ctx, `
		INSERT INTO checks (website, started_at, ended_at, found, new, failed, error)
		VALUES ($1, $2, $3, $4::bigint, $5::bigint, $6::bigint, $7)
		ON CONFLICT (website, started_at) DO NOTHING`,
		c.Website, millis(c.StartedAt), millis(c.EndedAt), c.Found, c.New, c.Failed, c.Error)
	return wrap("save the check", err)
}

func same[T comparable](a, b *T) bool {
	if a == nil || b == nil {
		return a == b
	}
	return *a == *b
}
