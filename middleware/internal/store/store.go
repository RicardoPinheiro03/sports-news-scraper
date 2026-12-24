// Package store saves the articles, the cleaning jobs and the check reports in PostgreSQL.
//
// The transactions take their locks in this order: one advisory lock, article rows, job rows,
// club rows. Keep to it in new code, so that two pods can't block each other.
package store

import (
	"context"
	"errors"
	"fmt"
	"hash/fnv"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

const connectTimeout = 5 * time.Second

// Store is the database of the middleware. It is safe for concurrent use.
type Store struct {
	pool *pgxpool.Pool
}

// Open prepares the connections, but does not connect yet. So a stopped database is not an
// error here, only a bad URL. maxConns is the largest number of connections, but a value for
// pool_max_conns in the URL wins.
func Open(ctx context.Context, databaseURL string, maxConns int) (*Store, error) {
	cfg, err := pgxpool.ParseConfig(databaseURL)
	if err != nil {
		// The cause can contain the URL with its password, so it is left out.
		return nil, errors.New("the database URL is not valid")
	}
	if !strings.Contains(databaseURL, "pool_max_conns") {
		cfg.MaxConns = int32(maxConns)
	}
	if cfg.ConnConfig.ConnectTimeout == 0 {
		cfg.ConnConfig.ConnectTimeout = connectTimeout
	}
	cfg.AfterConnect = func(_ context.Context, c *pgx.Conn) error {
		c.TypeMap().RegisterType(&pgtype.Type{
			Name:  "timestamptz",
			OID:   pgtype.TimestamptzOID,
			Codec: &pgtype.TimestamptzCodec{ScanLocation: time.UTC},
		})
		return nil
	}
	pool, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		return nil, fmt.Errorf("open the database: %w", err)
	}
	return &Store{pool: pool}, nil
}

// Close waits for the running calls and closes all connections.
func (s *Store) Close() { s.pool.Close() }

// Ping checks that the database answers.
func (s *Store) Ping(ctx context.Context) error {
	if err := s.pool.Ping(ctx); err != nil {
		return fmt.Errorf("ping the database: %w", err)
	}
	return nil
}

// inTx runs f in one transaction. The code depends on READ COMMITTED: after a wait for a
// lock, the next query must see what the other transaction saved.
func (s *Store) inTx(ctx context.Context, f func(pgx.Tx) error) error {
	return pgx.BeginTxFunc(ctx, s.pool, pgx.TxOptions{IsoLevel: pgx.ReadCommitted}, f)
}

// lockSpace separates the advisory locks for different things.
type lockSpace int32

const (
	lockMigration lockSpace = iota + 1
	lockURL
	lockNewspaper
	lockArticle
)

// lock waits for an advisory lock and holds it until the end of the transaction. Two keys
// can share a lock by accident. That only costs time, because a transaction takes just one.
func lock(ctx context.Context, tx pgx.Tx, space lockSpace, key string) error {
	h := fnv.New32a()
	_, _ = h.Write([]byte(key)) // never fails
	_, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock($1, $2)`, int32(space), int32(h.Sum32()))
	return err
}

func idKey(id int64) string { return strconv.FormatInt(id, 10) }

// wrap adds what we tried to do, and marks data that the database will never accept.
func wrap(action string, err error) error {
	if err == nil {
		return nil
	}
	var pg *pgconn.PgError
	if errors.As(err, &pg) && (pgerrClass(pg.Code) == "22" || pg.Code == "23514") {
		return fmt.Errorf("%s: %w: %w", action, news.ErrRejected, err)
	}
	return fmt.Errorf("%s: %w", action, err)
}

// pgerrClass is the first part of an SQLSTATE. Class 22 means bad data.
func pgerrClass(code string) string {
	if len(code) < 2 {
		return ""
	}
	return code[:2]
}

// millis cuts a time to what the database and Redis keep. PostgreSQL alone would round it.
func millis(t time.Time) time.Time { return t.UTC().Truncate(time.Millisecond) }

func millisOrNil(t *time.Time) *time.Time {
	if t == nil {
		return nil
	}
	m := millis(*t)
	return &m
}
