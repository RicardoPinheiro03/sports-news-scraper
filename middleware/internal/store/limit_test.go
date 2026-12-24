package store

import (
	"context"
	"errors"
	"net/url"
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/testnet"
)

const testLimit = time.Second

// openThroughProxy gives a store with a short limit, and with some open connections.
func openThroughProxy(t *testing.T, databaseURL string) (*Store, *testnet.Proxy) {
	t.Helper()
	u, err := url.Parse(databaseURL)
	must(t, err)
	proxy := testnet.NewProxy(t, u.Host)
	u.Host = proxy.Addr()
	s := open(t, u.String())
	t.Cleanup(proxy.Cut) // before Close, which waits for frozen connections
	s.SetCallLimit(testLimit)
	for range 2 {
		conn, err := s.pool.Acquire(t.Context())
		must(t, err)
		defer conn.Release()
	}
	return s, proxy
}

func nothing(context.Context, *news.Visible) error { return nil }

// calls has every public method that uses the database.
var calls = map[string]func(context.Context, *Store) error{
	"Ping":    func(ctx context.Context, s *Store) error { return s.Ping(ctx) },
	"Migrate": func(ctx context.Context, s *Store) error { return s.Migrate(ctx) },
	"RawTextKey": func(ctx context.Context, s *Store) error {
		_, _, err := s.RawTextKey(ctx, "https://abola.example/1")
		return err
	},
	"SaveRaw": func(ctx context.Context, s *Store) error {
		_, err := s.SaveRaw(ctx, article("abola", "1"), nil)
		return err
	},
	"SaveCheck": func(ctx context.Context, s *Store) error { return s.SaveCheck(ctx, news.Check{Website: "abola"}) },
	"ClaimJob": func(ctx context.Context, s *Store) error {
		_, err := s.ClaimJob(ctx, lease)
		return err
	},
	"CompleteJob": func(ctx context.Context, s *Store) error {
		_, err := s.CompleteJob(ctx, news.Job{}, "x", nil)
		return err
	},
	"RetryJob": func(ctx context.Context, s *Store) error { return s.RetryJob(ctx, news.Job{}, 0, true, "") },
	"FailJob":  func(ctx context.Context, s *Store) error { return s.FailJob(ctx, news.Job{}, "") },
	"RetryFailed": func(ctx context.Context, s *Store) error {
		_, err := s.RetryFailed(ctx)
		return err
	},
	"CachedIDs": func(ctx context.Context, s *Store) error {
		_, err := s.CachedIDs(ctx, 1, 1)
		return err
	},
	"WithVisible": func(ctx context.Context, s *Store) error { return s.WithVisible(ctx, 1, nothing) },
}

// temporary checks an error of our own limit. It must not look like a stop of the caller.
func temporary(t *testing.T, err error, start time.Time) {
	t.Helper()
	if err == nil || errors.Is(err, news.ErrRejected) || errors.Is(err, context.DeadlineExceeded) || errors.Is(err, context.Canceled) {
		t.Errorf("got %v, want a temporary error that is not a stop", err)
	}
	if took := time.Since(start); took > 10*testLimit {
		t.Errorf("the call took %s, the limit is %s", took, testLimit)
	}
}

func TestFrozenConnections(t *testing.T) {
	database := newDatabase(t)
	must(t, open(t, database).Migrate(t.Context()))
	for name, call := range calls {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			s, proxy := openThroughProxy(t, database)
			// Without the limit of the store, the test ends here and not after 15 minutes.
			ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
			defer cancel()
			proxy.Freeze()
			start := time.Now()
			temporary(t, call(ctx, s), start)
			if err := call(ctx, s); err != nil {
				t.Errorf("the next call: %v", err)
			}
		})
	}
}

func TestConnectionFreezesBeforeTheCommit(t *testing.T) {
	database := newDatabase(t)
	must(t, open(t, database).Migrate(t.Context()))
	s, proxy := openThroughProxy(t, database)
	start := time.Now()
	temporary(t, s.WithVisible(t.Context(), 1, func(context.Context, *news.Visible) error {
		proxy.Freeze()
		return nil
	}), start)
	must(t, s.WithVisible(t.Context(), 2, nothing))
}

func TestStopOfTheCallerStaysAStop(t *testing.T) {
	s, proxy := openThroughProxy(t, newDatabase(t))
	proxy.Freeze()
	ctx, cancel := context.WithTimeout(t.Context(), 50*time.Millisecond)
	defer cancel()
	if _, err := s.ClaimJob(ctx, lease); !errors.Is(err, context.DeadlineExceeded) {
		t.Errorf("got %v, want the limit of the caller", err)
	}
	ctx, cancel = context.WithCancel(t.Context())
	time.AfterFunc(50*time.Millisecond, cancel)
	if _, err := s.ClaimJob(ctx, lease); !errors.Is(err, context.Canceled) {
		t.Errorf("got %v, want the stop of the caller", err)
	}
}

func TestMigrateLimits(t *testing.T) {
	database := newDatabase(t)
	other := connect(t, database)
	_, err := other.Exec(t.Context(), `SELECT pg_advisory_lock($1, 0)`, int32(lockMigration))
	must(t, err)
	s := open(t, withSettings(t, database, "lock_timeout", "0", "statement_timeout", "0"))
	s.SetCallLimit(100 * time.Millisecond)
	start := time.Now()
	temporary(t, s.Migrate(t.Context()), start)
	_, err = other.Exec(t.Context(), `SELECT pg_advisory_unlock_all()`)
	must(t, err)

	s = open(t, database)
	s.migrateLimit = 100 * time.Millisecond
	other = connect(t, database)
	_, err = other.Exec(t.Context(), `CREATE TABLE schema_migrations (version integer PRIMARY KEY)`)
	must(t, err)
	tx, err := other.Begin(t.Context())
	must(t, err)
	_, err = tx.Exec(t.Context(), `LOCK TABLE schema_migrations`)
	must(t, err)
	start = time.Now()
	temporary(t, s.Migrate(t.Context()), start)
}

func TestDefaultLimitsAreLongerThanTheOnesOfTheServer(t *testing.T) {
	statement, err := time.ParseDuration(serverSettings["statement_timeout"])
	must(t, err)
	s := open(t, "postgres://test@127.0.0.1:1/test")
	if s.callLimit <= statement || s.visibleCallLimit <= s.visibleLimit || s.migrateLimit <= s.callLimit {
		t.Errorf("the limits are %s, %s and %s", s.callLimit, s.visibleCallLimit, s.migrateLimit)
	}
}
