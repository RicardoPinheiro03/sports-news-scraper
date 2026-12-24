package store

import (
	"errors"
	"strings"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgconn"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

func TestOpenRefusesABadURLWithoutShowingIt(t *testing.T) {
	for _, u := range []string{"postgres://user:hidden@host:port/db", "postgres://user:hidden@host/db?sslmode=wrong", "user:hidden"} {
		_, err := Open(t.Context(), u, 10)
		if err == nil {
			t.Fatalf("no error for a bad URL")
		}
		if strings.Contains(err.Error(), "hidden") {
			t.Errorf("the error shows the password: %v", err)
		}
	}
}

func TestStoppedDatabaseIsATemporaryError(t *testing.T) {
	ctx := t.Context()
	s := open(t, "postgres://test:hidden@127.0.0.1:1/test")
	_, _, keyErr := s.RawTextKey(ctx, "https://abola.example/1")
	_, saveErr := s.SaveRaw(ctx, article("abola", "1"), nil)
	_, claimErr := s.ClaimJob(ctx, lease)
	_, completeErr := s.CompleteJob(ctx, news.Job{}, "x", nil)
	_, failedErr := s.RetryFailed(ctx)
	_, idsErr := s.CachedIDs(ctx, 1, 1)
	for name, err := range map[string]error{
		"Ping": s.Ping(ctx), "Migrate": s.Migrate(ctx), "RawTextKey": keyErr, "SaveRaw": saveErr,
		"SaveCheck": s.SaveCheck(ctx, news.Check{}), "ClaimJob": claimErr, "CompleteJob": completeErr,
		"RetryJob": s.RetryJob(ctx, news.Job{}, 0, true, ""), "FailJob": s.FailJob(ctx, news.Job{}, ""),
		"RetryFailed": failedErr, "CachedIDs": idsErr, "WithVisible": s.WithVisible(ctx, 1, nil),
	} {
		if err == nil || errors.Is(err, news.ErrRejected) {
			t.Errorf("%s: got %v, want a temporary error", name, err)
		} else if strings.Contains(err.Error(), "hidden") {
			t.Errorf("%s shows the password", name)
		}
	}
}

func TestPing(t *testing.T) {
	must(t, open(t, newDatabase(t)).Ping(t.Context()))
}

func TestWrap(t *testing.T) {
	if wrap("x", nil) != nil {
		t.Error("nil became an error")
	}
	for code, rejected := range map[string]bool{
		"22021": true, "22003": true, "23514": true,
		"23505": false, "23503": false, "40001": false, "40P01": false, "57P01": false,
		"55P03": false, "57014": false, "25P03": false, "": false,
	} {
		cause := &pgconn.PgError{Code: code}
		err := wrap("x", cause)
		equal(t, "rejected "+code, errors.Is(err, news.ErrRejected), rejected)
		if !errors.Is(err, cause) {
			t.Errorf("%s: the cause is lost", code)
		}
	}
}

func TestMillis(t *testing.T) {
	lisbon := time.FixedZone("", 3600)
	got := millis(time.Date(2026, 7, 1, 13, 0, 0, 1_999_999, lisbon))
	equal(t, "time", got, time.Date(2026, 7, 1, 12, 0, 0, 1_000_000, time.UTC))
	if millisOrNil(nil) != nil {
		t.Error("nil became a time")
	}
}

func TestNormalizeTitle(t *testing.T) {
	for in, want := range map[string]string{
		"Vitória de Guimarães":              "vitoria de guimaraes",
		"  «Um  título»:\u00a0NOVO – 2-1! ": "um titulo novo 2 1",
		"Vito\u0301ria":                     "vitoria",
		"golo/golo":                         "golo golo",
		"?! …":                              "",
		"":                                  "",
	} {
		equal(t, in, normalizeTitle(in), want)
	}
}

func TestNumberOfConnections(t *testing.T) {
	for u, want := range map[string]int32{
		"postgres://user@localhost/db":                  7,
		"postgres://user@localhost/db?pool_max_conns=3": 3,
		"host=localhost user=user pool_max_conns=3":     3,
	} {
		s, err := Open(t.Context(), u, 7)
		must(t, err)
		equal(t, u, s.pool.Config().MaxConns, want)
		s.Close()
	}
}

func TestServerSettings(t *testing.T) {
	database := newDatabase(t)
	show := func(s *Store, name string) string {
		t.Helper()
		return query[string](t, s, `SELECT current_setting($1)`, name)
	}
	s := open(t, database)
	for name, want := range map[string]string{
		"idle_in_transaction_session_timeout": "1min", "lock_timeout": "10s", "statement_timeout": "30s",
		"tcp_keepalives_idle": "30", "tcp_keepalives_interval": "10", "tcp_keepalives_count": "3",
		"tcp_user_timeout": "60000", // PostgreSQL shows this one in milliseconds
	} {
		equal(t, name, show(s, name), want)
	}

	s = open(t, withSettings(t, database, "lock_timeout", "7s", "options", "-c statement_timeout=8s"))
	equal(t, "from the URL", show(s, "lock_timeout"), "7s")
	equal(t, "from the options in the URL", show(s, "statement_timeout"), "8s")
	equal(t, "not in the URL", show(s, "idle_in_transaction_session_timeout"), "1min")
}

func TestLongWaitForALockIsATemporaryError(t *testing.T) {
	database := newDatabase(t)
	s := open(t, database)
	must(t, s.Migrate(t.Context()))
	a := article("abola", "1")
	id := save(t, s, a).ID
	a.Title = "Raw 2"

	for setting, code := range map[string]string{"lock_timeout": "55P03", "statement_timeout": "57014"} {
		impatient := open(t, withSettings(t, database, setting, "100ms"))
		tx, err := s.pool.Begin(t.Context())
		must(t, err)
		_, err = tx.Exec(t.Context(), `SELECT FROM articles WHERE id = $1 FOR UPDATE`, id)
		must(t, err)
		_, err = impatient.SaveRaw(t.Context(), a, nil)
		must(t, tx.Rollback(t.Context()))
		var pg *pgconn.PgError
		if !errors.As(err, &pg) || pg.Code != code || errors.Is(err, news.ErrRejected) {
			t.Errorf("%s: got %v, want a temporary error %s", setting, err, code)
		}
	}
	equal(t, "the next try", save(t, s, a).NeedsCleaning, true)
}
