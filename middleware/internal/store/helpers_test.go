package store

import (
	"context"
	"crypto/rand"
	"net/url"
	"os"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

const lease = time.Minute

// base is the time of all test articles.
var base = time.Date(2026, 3, 1, 12, 0, 0, 0, time.UTC)

func serverURL() string {
	if u := os.Getenv("TEST_POSTGRES_URL"); u != "" {
		return u
	}
	return "postgres://test:test@127.0.0.1:55432/test"
}

func connect(t *testing.T, databaseURL string) *pgx.Conn {
	t.Helper()
	conn, err := pgx.Connect(t.Context(), databaseURL)
	if err != nil {
		t.Fatalf("PostgreSQL for the tests is not reachable: %v", err)
	}
	t.Cleanup(func() { _ = conn.Close(context.Background()) })
	return conn
}

// newDatabase creates an empty database and drops it after the test.
func newDatabase(t *testing.T) string {
	t.Helper()
	admin := connect(t, serverURL())
	name := "store_" + strings.ToLower(rand.Text())
	if _, err := admin.Exec(t.Context(), "CREATE DATABASE "+name); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		if _, err := admin.Exec(context.Background(), "DROP DATABASE "+name+" WITH (FORCE)"); err != nil {
			t.Errorf("drop the test database: %v", err)
		}
	})
	u, err := url.Parse(serverURL())
	if err != nil {
		t.Fatal(err)
	}
	u.Path = "/" + name
	return u.String()
}

// withSettings adds names and values to the query of a database URL.
func withSettings(t *testing.T, databaseURL string, pairs ...string) string {
	t.Helper()
	u, err := url.Parse(databaseURL)
	must(t, err)
	q := u.Query()
	for pair := range slices.Chunk(pairs, 2) {
		q.Set(pair[0], pair[1])
	}
	// pgx does not read a plus sign as a space.
	u.RawQuery = strings.ReplaceAll(q.Encode(), "+", "%20")
	return u.String()
}

func open(t *testing.T, databaseURL string) *Store {
	t.Helper()
	s, err := Open(t.Context(), databaseURL, 10)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(s.Close)
	return s
}

// newStore gives a store with all tables.
func newStore(t *testing.T) *Store {
	t.Helper()
	s := open(t, newDatabase(t))
	must(t, s.Migrate(t.Context()))
	return s
}

func must(t *testing.T, err error) {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
}

func equal[T comparable](t *testing.T, what string, got, want T) {
	t.Helper()
	if got != want {
		t.Errorf("%s: got %v, want %v", what, got, want)
	}
}

func equalList[T comparable](t *testing.T, what string, got, want []T) {
	t.Helper()
	if !slices.Equal(got, want) {
		t.Errorf("%s: got %v, want %v", what, got, want)
	}
}

// article is a free article of A Bola, with the raw key "<website>/raw/1".
func article(website, path string) news.Raw {
	return news.Raw{
		Newspaper:   "A Bola",
		Website:     website,
		URL:         "https://" + website + ".example/" + path,
		Title:       "Raw " + path,
		Tags:        []string{"benfica"},
		Section:     new("futebol"),
		IsPremium:   new(false),
		PublishedAt: new(base),
		SeenAt:      base.Add(time.Minute),
	}
}

func save(t *testing.T, s *Store, a news.Raw) news.SaveResult {
	t.Helper()
	res, err := s.SaveRaw(t.Context(), a, new(a.Website+"/raw/1"))
	must(t, err)
	return res
}

func claim(t *testing.T, s *Store) *news.Job {
	t.Helper()
	job, err := s.ClaimJob(t.Context(), lease)
	must(t, err)
	return job
}

// saveAndClaim saves an article and takes its job. No other job may be due.
func saveAndClaim(t *testing.T, s *Store, a news.Raw) news.Job {
	t.Helper()
	res := save(t, s, a)
	job := claim(t, s)
	if job == nil || job.ArticleID != res.ID {
		t.Fatalf("got job %v, want one for the article %d", job, res.ID)
	}
	return *job
}

func complete(t *testing.T, s *Store, job news.Job, title string) news.CompleteResult {
	t.Helper()
	res, err := s.CompleteJob(t.Context(), job, title, new(job.Website+"/clean/1"))
	must(t, err)
	return res
}

// saveClean saves an article and cleans it.
func saveClean(t *testing.T, s *Store, a news.Raw, title string) news.CompleteResult {
	t.Helper()
	return complete(t, s, saveAndClaim(t, s, a), title)
}

func visible(t *testing.T, s *Store, id int64) *news.Visible {
	t.Helper()
	var got *news.Visible
	must(t, s.WithVisible(t.Context(), id, func(_ context.Context, v *news.Visible) error {
		got = v
		return nil
	}))
	return got
}

// query reads one value.
func query[T any](t *testing.T, s *Store, sql string, args ...any) T {
	t.Helper()
	var v T
	if err := s.pool.QueryRow(t.Context(), sql, args...).Scan(&v); err != nil {
		t.Fatalf("%s: %v", sql, err)
	}
	return v
}

func exec(t *testing.T, s *Store, sql string, args ...any) {
	t.Helper()
	if _, err := s.pool.Exec(t.Context(), sql, args...); err != nil {
		t.Fatalf("%s: %v", sql, err)
	}
}

func status(t *testing.T, s *Store, id int64) string {
	t.Helper()
	return query[string](t, s, `SELECT status FROM articles WHERE id = $1`, id)
}

func count(t *testing.T, s *Store, table string) int {
	t.Helper()
	return query[int](t, s, "SELECT count(*) FROM "+table)
}

// waitForBlocked waits until n queries in the database of the test wait for a lock.
func waitForBlocked(t *testing.T, s *Store, n int) {
	t.Helper()
	ctx, cancel := context.WithTimeout(t.Context(), 20*time.Second)
	defer cancel()
	for {
		var got int
		if err := s.pool.QueryRow(ctx, `
			SELECT count(*) FROM pg_stat_activity
			WHERE datname = current_database() AND wait_event_type = 'Lock'`).Scan(&got); err != nil {
			t.Fatalf("wait for %d blocked queries: %v", n, err)
		}
		if got >= n {
			return
		}
	}
}
