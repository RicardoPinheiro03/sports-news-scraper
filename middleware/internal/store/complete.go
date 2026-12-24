package store

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// cleaned is the article of a finished job.
type cleaned struct {
	id          int64
	title       string
	textKey     *string
	newspaper   string
	firstSeenAt time.Time
	sortAt      time.Time
	wasVisible  bool
}

// CompleteJob saves the clean title and the key of the clean text, which must already be in
// the article storage. If another article has the same news, the two become one.
func (s *Store) CompleteJob(ctx context.Context, job news.Job, cleanTitle string, cleanKey *string) (_ news.CompleteResult, err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	var res news.CompleteResult
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		n := cleaned{id: job.ArticleID, title: cleanTitle, textKey: cleanKey}
		current, err := lockForComplete(ctx, tx, &n, job.Token)
		if err != nil {
			return err
		}
		if !current {
			res.Stale = true
			return nil
		}
		twin, err := findSameNews(ctx, tx, n)
		if err != nil {
			return err
		}
		if twin != 0 {
			res = news.CompleteResult{VisibleID: twin, Changed: true}
			if n.wasVisible {
				res.RemovedID = n.id
			}
			return merge(ctx, tx, n, twin)
		}
		res = news.CompleteResult{VisibleID: n.id, New: !n.wasVisible, Changed: n.wasVisible}
		if _, err := tx.Exec(ctx, `
			UPDATE articles SET title = $2, clean_text_key = $3, status = 'clean' WHERE id = $1`,
			n.id, n.title, n.textKey); err != nil {
			return err
		}
		return deleteJob(ctx, tx, n.id)
	})
	if err != nil {
		return news.CompleteResult{}, wrap("complete a job", err)
	}
	return res, nil
}

// lockForComplete locks the newspaper and the article, and fills in the rest of n. It gives
// false when the article changed or is gone.
func lockForComplete(ctx context.Context, tx pgx.Tx, n *cleaned, token int64) (bool, error) {
	err := tx.QueryRow(ctx, `SELECT newspaper FROM articles WHERE id = $1`, n.id).Scan(&n.newspaper)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	// One at a time per newspaper. Otherwise two pods could each save one half of a pair and
	// not see the other half.
	if err := lock(ctx, tx, lockNewspaper, n.newspaper); err != nil {
		return false, err
	}
	err = tx.QueryRow(ctx, `
		SELECT first_seen_at, sort_at, title IS NOT NULL FROM articles WHERE id = $1 FOR UPDATE`, n.id).
		Scan(&n.firstSeenAt, &n.sortAt, &n.wasVisible)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	tag, err := tx.Exec(ctx, `
		SELECT FROM cleaning_jobs WHERE article_id = $1 AND token = $2 FOR UPDATE`, n.id, token)
	return tag.RowsAffected() == 1, err
}

// findSameNews gives the id of the visible article with the same news, or 0. It must have
// the same newspaper and title, a time at most 72 hours away, and no website in common:
// two articles on one website are different news.
func findSameNews(ctx context.Context, tx pgx.Tx, n cleaned) (int64, error) {
	title := normalizeTitle(n.title)
	if title == "" {
		return 0, nil
	}
	rows, err := tx.Query(ctx, `
		SELECT a.id, a.title FROM articles a
		WHERE a.newspaper = $2 AND a.title IS NOT NULL AND a.id <> $1
		  AND a.sort_at BETWEEN $3::timestamptz - interval '72 hours' AND $3::timestamptz + interval '72 hours'
		  AND NOT EXISTS (
			SELECT FROM article_links theirs JOIN article_links ours USING (website)
			WHERE theirs.article_id = a.id AND ours.article_id = $1)
		ORDER BY abs(extract(epoch FROM a.sort_at - $3::timestamptz)), a.id`, n.id, n.newspaper, n.sortAt)
	if err != nil {
		return 0, err
	}
	defer rows.Close()
	for rows.Next() {
		var id int64
		var other string
		if err := rows.Scan(&id, &other); err != nil {
			return 0, err
		}
		if normalizeTitle(other) == title {
			return id, nil
		}
	}
	return 0, rows.Err()
}

// merge moves everything of the article n to the article twin, and deletes n. The version of
// the newspaper's own website wins over the one of the backup website.
func merge(ctx context.Context, tx pgx.Tx, n cleaned, twin int64) error {
	if _, err := tx.Exec(ctx, `SELECT FROM articles WHERE id = $1 FOR UPDATE`, twin); err != nil {
		return err
	}
	var better bool
	if err := tx.QueryRow(ctx, `
		SELECT EXISTS (SELECT FROM article_links WHERE article_id = $1 AND website <> $3)
		   AND NOT EXISTS (SELECT FROM article_links WHERE article_id = $2 AND website <> $3)`,
		n.id, twin, news.Backup).Scan(&better); err != nil {
		return err
	}
	if better {
		if _, err := tx.Exec(ctx, `
			UPDATE articles t
			SET title_raw = n.title_raw, title = $3, section = n.section, is_premium = n.is_premium,
			    published_at = n.published_at, raw_text_key = n.raw_text_key, clean_text_key = $4,
			    updated_at = n.updated_at, status = 'clean'
			FROM articles n WHERE t.id = $2 AND n.id = $1`, n.id, twin, n.title, n.textKey); err != nil {
			return err
		}
		if err := deleteJob(ctx, tx, twin); err != nil {
			return err
		}
	}
	if _, err := tx.Exec(ctx, `
		UPDATE articles SET first_seen_at = LEAST(first_seen_at, $2) WHERE id = $1`,
		twin, n.firstSeenAt); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `
		UPDATE article_links SET article_id = $2 WHERE article_id = $1`, n.id, twin); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO article_clubs (article_id, club_id)
		SELECT $2, club_id FROM article_clubs WHERE article_id = $1
		ON CONFLICT DO NOTHING`, n.id, twin); err != nil {
		return err
	}
	// The clubs and the job of n go with it.
	_, err := tx.Exec(ctx, `DELETE FROM articles WHERE id = $1`, n.id)
	return err
}

func deleteJob(ctx context.Context, tx pgx.Tx, id int64) error {
	_, err := tx.Exec(ctx, `DELETE FROM cleaning_jobs WHERE article_id = $1`, id)
	return err
}
