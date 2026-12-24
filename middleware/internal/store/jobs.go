package store

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// ClaimJob takes the job that waits the longest, or gives nil when there is nothing to do.
// If the job is not finished within the lease, for example after a crash, it can be taken
// again.
func (s *Store) ClaimJob(ctx context.Context, lease time.Duration) (_ *news.Job, err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	var j news.Job
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		if err := tx.QueryRow(ctx, `
			UPDATE cleaning_jobs SET next_at = now() + $1::interval
			WHERE article_id = (
				SELECT article_id FROM cleaning_jobs WHERE next_at <= now()
				ORDER BY next_at, article_id LIMIT 1 FOR UPDATE SKIP LOCKED)
			RETURNING article_id, token, attempts`, lease).
			Scan(&j.ArticleID, &j.Token, &j.Attempts); err != nil {
			return err
		}
		// A second query, because one query could give the new token with the old title when
		// the article changes at the same moment. The locked job row now stops such a change.
		return tx.QueryRow(ctx, `
			SELECT l.website, a.title_raw, a.raw_text_key, a.is_premium
			FROM articles a JOIN article_links l ON l.article_id = a.id
			WHERE a.id = $1 ORDER BY l.website = $2, l.url LIMIT 1`, j.ArticleID, news.Backup).
			Scan(&j.Website, &j.Title, &j.RawTextKey, &j.IsPremium)
	})
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, wrap("claim a job", err)
	}
	return &j, nil
}

// RetryJob makes the job due again after the delay. It does nothing when the article changed
// in the meantime. The reason must not contain article text.
func (s *Store) RetryJob(ctx context.Context, job news.Job, delay time.Duration, countAttempt bool, reason string) (err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	_, err = s.pool.Exec(ctx, `
		UPDATE cleaning_jobs
		SET next_at = now() + $3::interval, last_error = $5,
		    attempts = attempts + CASE WHEN $4 THEN 1 ELSE 0 END,
		    deferrals = deferrals + CASE WHEN $4 THEN 0 ELSE 1 END
		WHERE article_id = $1 AND token = $2`,
		job.ArticleID, job.Token, delay, countAttempt, reason)
	return wrap("retry a job", err)
}

// FailJob gives up on the article until it changes or RetryFailed is called. Users still see
// its last clean version, if there is one. It does nothing when the article changed in the
// meantime. The reason must not contain article text.
func (s *Store) FailJob(ctx context.Context, job news.Job, reason string) (err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		// The article first, because SaveRaw and CompleteJob lock in this order too.
		if _, err := tx.Exec(ctx, `SELECT FROM articles WHERE id = $1 FOR UPDATE`, job.ArticleID); err != nil {
			return err
		}
		tag, err := tx.Exec(ctx, `
			UPDATE cleaning_jobs SET next_at = 'infinity', last_error = $3
			WHERE article_id = $1 AND token = $2`, job.ArticleID, job.Token, reason)
		if err != nil || tag.RowsAffected() == 0 {
			return err
		}
		_, err = tx.Exec(ctx, `UPDATE articles SET status = 'failed' WHERE id = $1`, job.ArticleID)
		return err
	})
	return wrap("fail a job", err)
}

// RetryFailed gives every failed article a new job, and says how many there were.
func (s *Store) RetryFailed(ctx context.Context) (_ int, err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	var n int
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		rows, err := tx.Query(ctx, `UPDATE articles SET status = 'raw' WHERE status = 'failed' RETURNING id`)
		if err != nil {
			return err
		}
		ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
		if err != nil {
			return err
		}
		for _, id := range ids {
			if err := newJob(ctx, tx, id); err != nil {
				return err
			}
		}
		n = len(ids)
		return nil
	})
	if err != nil {
		return 0, wrap("retry the failed articles", err)
	}
	return n, nil
}
