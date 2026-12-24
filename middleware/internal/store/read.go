package store

import (
	"context"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// errFunction ends the transaction when the function of WithVisible fails. It is not the error of
// the function, because a slow Redis is not a problem of the database.
var errFunction = errors.New("the function failed")

// WithVisible calls f with the article as users see it now, or with nil when they can't see
// it. No other WithVisible for this id runs until f returns, in any pod. So when f writes to
// Redis, the last writer always has the newest version. An error of f is given back as it is.
//
// The context of f ends after 45 seconds, because PostgreSQL closes a transaction that does
// nothing for longer than 60 seconds, and then the lock is gone.
//
// f must not call the Store: it holds one connection, and could wait in vain for a second.
func (s *Store) WithVisible(ctx context.Context, id int64, f func(context.Context, *news.Visible) error) (err error) {
	var fErr error
	defer func() { // after end, which must not change the error of f
		if fErr != nil {
			err = fErr
		}
	}()
	ctx, end := s.limit(ctx, s.visibleCallLimit)
	defer end(&err)
	err = s.inTx(ctx, func(tx pgx.Tx) error {
		if err := lock(ctx, tx, lockArticle, idKey(id)); err != nil {
			return err
		}
		v, err := readVisible(ctx, tx, id)
		if err != nil {
			return err
		}
		limited, cancel := context.WithTimeout(ctx, s.visibleLimit)
		defer cancel()
		if fErr = f(limited, v); fErr != nil {
			return errFunction
		}
		return nil
	})
	return wrap(fmt.Sprintf("read the article %d", id), err)
}

func readVisible(ctx context.Context, tx pgx.Tx, id int64) (*news.Visible, error) {
	var v news.Visible
	err := tx.QueryRow(ctx, `
		SELECT id, newspaper, title, url, website, section, is_premium, clean_text_key,
		       published_at, first_seen_at, updated_at, sort_at, clubs
		FROM visible_articles WHERE id = $1`, id).
		Scan(&v.ID, &v.Newspaper, &v.Title, &v.URL, &v.Website, &v.Section, &v.IsPremium, &v.CleanTextKey,
			&v.PublishedAt, &v.FirstSeenAt, &v.UpdatedAt, &v.SortAt, &v.Clubs)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &v, nil
}

// CachedIDs gives the articles that belong in Redis, newest first: the newest feedSize of
// all, and the newest clubSize of each club.
func (s *Store) CachedIDs(ctx context.Context, feedSize, clubSize int) (_ []int64, err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	rows, err := s.pool.Query(ctx, `
		SELECT id FROM articles WHERE id IN (
			(SELECT id FROM articles WHERE title IS NOT NULL
			 ORDER BY sort_at DESC, id DESC LIMIT $1)
			UNION
			SELECT newest.id FROM clubs c CROSS JOIN LATERAL (
				SELECT a.id FROM article_clubs ac JOIN articles a ON a.id = ac.article_id
				WHERE ac.club_id = c.id AND a.title IS NOT NULL
				ORDER BY a.sort_at DESC, a.id DESC LIMIT $2) newest)
		ORDER BY sort_at DESC, id DESC`, feedSize, clubSize)
	if err != nil {
		return nil, wrap("read the newest articles", err)
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
	return ids, wrap("read the newest articles", err)
}
