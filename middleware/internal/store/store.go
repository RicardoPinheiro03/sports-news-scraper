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

const (
	connectTimeout = 5 * time.Second
	// visibleLimit is how long the function of WithVisible may run. It must be shorter than
	// idle_in_transaction_session_timeout, or the lock is lost while the function still writes.
	visibleLimit = 45 * time.Second

	// How long a call may take, also when the network drops every byte. The settings of the
	// server can't end such a wait. Each limit is a bit longer than the one it backs up:
	// statement_timeout and visibleLimit.
	callLimit        = 40 * time.Second
	visibleCallLimit = 55 * time.Second
	migrateLimit     = 10 * time.Minute
	closeLimit       = 5 * time.Second
)

// serverSettings make PostgreSQL end the work of a pod that is dead or frozen. If not, its
// locks could stop the other pods for hours. A setting in the database URL wins.
var serverSettings = map[string]string{
	"idle_in_transaction_session_timeout": "60s",
	"lock_timeout":                        "10s",
	"statement_timeout":                   "30s",
	// A connection without any answer is closed after about 60 seconds.
	"tcp_keepalives_idle":     "30",
	"tcp_keepalives_interval": "10",
	"tcp_keepalives_count":    "3",
	"tcp_user_timeout":        "60s",
}

// Store is the database of the middleware. It is safe for concurrent use.
type Store struct {
	pool             *pgxpool.Pool
	callLimit        time.Duration
	visibleLimit     time.Duration
	visibleCallLimit time.Duration
	migrateLimit     time.Duration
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
	params := cfg.ConnConfig.RuntimeParams
	for name, value := range serverSettings {
		// The URL can also set it with options=-c name=value.
		if _, ok := params[name]; !ok && !strings.Contains(params["options"], name) {
			params[name] = value
		}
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
	return &Store{
		pool: pool, callLimit: callLimit, visibleLimit: visibleLimit,
		visibleCallLimit: visibleCallLimit, migrateLimit: migrateLimit,
	}, nil
}

// SetCallLimit changes how long each call may take, except a migration that runs. It is for
// tests, and only before the first call.
func (s *Store) SetCallLimit(limit time.Duration) {
	s.callLimit, s.visibleCallLimit = limit, limit
}

// limit starts the time limit of a call. Every public method uses it, and gives its error to
// end. When the time is over and the caller did not stop, the error becomes a normal temporary
// one: it is not context.DeadlineExceeded, which could look like a stop.
func (s *Store) limit(ctx context.Context, limit time.Duration) (limited context.Context, end func(*error)) {
	limited, cancel := context.WithTimeout(ctx, limit)
	return limited, func(err *error) {
		cancel()
		if ctx.Err() != nil || !errors.Is(*err, context.DeadlineExceeded) {
			return
		}
		*err = fmt.Errorf("the database did not answer in time: %s", (*err).Error())
		// pgx closes only the connection of this call. The others are probably dead too, and
		// each of them would cost one more limit.
		s.pool.Reset()
	}
}

// Close waits for the running calls and closes all connections.
func (s *Store) Close() { s.pool.Close() }

// Ping checks that the database answers.
func (s *Store) Ping(ctx context.Context) (err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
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

// wrap adds what we tried to do, and marks data that the database will never accept. All
// other errors are temporary, also a wait for a lock (55P03) or a query (57014) that took too
// long.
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
