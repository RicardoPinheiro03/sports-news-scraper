package store

import (
	"errors"
	"os"
	"slices"
	"strings"
	"testing"
	"testing/fstest"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"golang.org/x/sync/errgroup"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// catalog describes every table, column, constraint, index and view, one per line.
const catalog = `
SELECT line FROM (
	SELECT format('%s %s column %s %s %s null=%s identity=%s generated=%s default=%s', c.relkind, c.relname,
		a.attnum, a.attname, format_type(a.atttypid, a.atttypmod), NOT a.attnotnull, a.attidentity,
		a.attgenerated, pg_get_expr(d.adbin, d.adrelid)) AS line, c.relname
	FROM pg_class c JOIN pg_attribute a ON a.attrelid = c.oid
	LEFT JOIN pg_attrdef d ON d.adrelid = c.oid AND d.adnum = a.attnum
	WHERE c.relnamespace = 'public'::regnamespace AND c.relkind IN ('r', 'v') AND a.attnum > 0
	UNION ALL
	SELECT format('%s constraint %s %s', c.relname, k.conname, pg_get_constraintdef(k.oid)), c.relname
	FROM pg_constraint k JOIN pg_class c ON c.oid = k.conrelid
	WHERE c.relnamespace = 'public'::regnamespace
	UNION ALL
	SELECT indexdef, tablename FROM pg_indexes WHERE schemaname = 'public'
	UNION ALL
	SELECT viewname || ' ' || definition, viewname FROM pg_views WHERE schemaname = 'public'
) x WHERE relname NOT IN ('cleaning_jobs', 'schema_migrations') ORDER BY line`

func readCatalog(t *testing.T, conn *pgx.Conn) []string {
	t.Helper()
	rows, err := conn.Query(t.Context(), catalog)
	must(t, err)
	lines, err := pgx.CollectRows(rows, pgx.RowTo[string])
	must(t, err)
	return lines
}

func readContract(t *testing.T, name string) string {
	t.Helper()
	b, err := os.ReadFile("../../../contracts/storage/" + name)
	must(t, err)
	return string(b)
}

func TestMigrateGivesTheTablesOfTheContract(t *testing.T) {
	contract := connect(t, newDatabase(t))
	_, err := contract.Exec(t.Context(), readContract(t, "schema.sql"))
	must(t, err)

	migrated := newDatabase(t)
	must(t, open(t, migrated).Migrate(t.Context()))

	want, got := readCatalog(t, contract), readCatalog(t, connect(t, migrated))
	if len(want) < 40 {
		t.Fatalf("the catalog query found only %d lines", len(want))
	}
	for _, line := range want {
		if !slices.Contains(got, line) {
			t.Errorf("missing after Migrate: %s", line)
		}
	}
	for _, line := range got {
		if !slices.Contains(want, line) {
			t.Errorf("not in the contract: %s", line)
		}
	}
}

func TestMigrateAddsTheClubs(t *testing.T) {
	s := newStore(t)
	equal(t, "clubs", count(t, s, "clubs"), 18)
	equal(t, "name", query[string](t, s, `SELECT name FROM clubs WHERE id = 'vitoria-de-guimaraes'`), "Vitória de Guimarães")
}

func TestMigrateAgainAndTogether(t *testing.T) {
	s := open(t, newDatabase(t))
	var g errgroup.Group
	for range 4 {
		g.Go(func() error { return s.Migrate(t.Context()) })
	}
	must(t, g.Wait())
	must(t, s.Migrate(t.Context()))
	equal(t, "migrations", count(t, s, "schema_migrations"), 1)
}

func TestMigrateRunsOnlyNewFilesInOrder(t *testing.T) {
	s := open(t, newDatabase(t))
	files := fstest.MapFS{"0001_a.sql": {Data: []byte(`CREATE TABLE a (n int); INSERT INTO a VALUES (1);`)}}
	must(t, s.migrate(t.Context(), files))
	files["0002_b.sql"] = &fstest.MapFile{Data: []byte(`INSERT INTO a VALUES (2);`)}
	files["0010_c.sql"] = &fstest.MapFile{Data: []byte(`INSERT INTO a SELECT 10 FROM a WHERE n = 2;`)}
	must(t, s.migrate(t.Context(), files))
	equal(t, "rows", query[string](t, s, `SELECT string_agg(n::text, ',' ORDER BY n) FROM a`), "1,2,10")
}

func TestMigrateKeepsNothingOfABrokenFile(t *testing.T) {
	s := open(t, newDatabase(t))
	files := fstest.MapFS{
		"0001_good.sql":   {Data: []byte(`CREATE TABLE good ();`)},
		"0002_broken.sql": {Data: []byte(`CREATE TABLE half (); SELECT 1/0;`)},
	}
	err := s.migrate(t.Context(), files)
	if err == nil || !strings.Contains(err.Error(), "0002_broken.sql") {
		t.Fatalf("got %v, want an error with the file name", err)
	}
	equal(t, "good exists", query[bool](t, s, `SELECT to_regclass('good') IS NOT NULL`), true)
	equal(t, "half exists", query[bool](t, s, `SELECT to_regclass('half') IS NOT NULL`), false)
	equal(t, "migrations", count(t, s, "schema_migrations"), 1)

	// The lock is free again, so the repaired file works.
	files["0002_broken.sql"] = &fstest.MapFile{Data: []byte(`CREATE TABLE half ();`)}
	must(t, s.migrate(t.Context(), files))
}

func TestSlowMigrationIsNotStopped(t *testing.T) {
	s := open(t, withSettings(t, newDatabase(t), "statement_timeout", "200ms"))
	files := fstest.MapFS{"0001_slow.sql": {Data: []byte(`SELECT pg_sleep(0.6); CREATE TABLE slow ();`)}}
	must(t, s.migrate(t.Context(), files))
	equal(t, "slow exists", query[bool](t, s, `SELECT to_regclass('slow') IS NOT NULL`), true)
}

func TestMigrateDoesNotWaitForeverForAnotherPod(t *testing.T) {
	database := newDatabase(t)
	other := connect(t, database)
	_, err := other.Exec(t.Context(), `SELECT pg_advisory_lock($1, 0)`, int32(lockMigration))
	must(t, err)

	s := open(t, withSettings(t, database, "lock_timeout", "100ms"))
	var pg *pgconn.PgError
	if err := s.Migrate(t.Context()); !errors.As(err, &pg) || pg.Code != "55P03" || errors.Is(err, news.ErrRejected) {
		t.Fatalf("got %v, want a temporary error", err)
	}
	must(t, other.Close(t.Context()))
	// The server frees the lock a moment after the other pod is gone.
	for range 50 {
		if err = s.Migrate(t.Context()); err == nil {
			break
		}
	}
	must(t, err)
}

func TestMigrateRefusesAFileWithoutNumber(t *testing.T) {
	s := open(t, newDatabase(t))
	if err := s.migrate(t.Context(), fstest.MapFS{"first.sql": {Data: []byte(`SELECT 1`)}}); err == nil {
		t.Error("no error")
	}
}

func TestReaderCanOnlyRead(t *testing.T) {
	// The role belongs to the whole server, so two test runs must not change it together.
	guard := connect(t, serverURL())
	_, err := guard.Exec(t.Context(), `SELECT pg_advisory_lock(hashtext('news_reader test'))`)
	must(t, err)

	database := newDatabase(t)
	must(t, open(t, database).Migrate(t.Context()))
	conn := connect(t, database)
	for range 2 { // the file can be run again
		_, err = conn.Exec(t.Context(), readContract(t, "reader.sql"))
		must(t, err)
	}
	var readOnly bool
	must(t, conn.QueryRow(t.Context(), `
		SELECT 'default_transaction_read_only=on' = ANY (rolconfig) FROM pg_roles
		WHERE rolname = 'news_reader'`).Scan(&readOnly))
	equal(t, "read-only by default", readOnly, true)

	_, err = conn.Exec(t.Context(), `SET ROLE news_reader`)
	must(t, err)
	for _, name := range []string{"visible_articles", "website_status", "articles", "article_links", "clubs", "article_clubs", "checks"} {
		if _, err := conn.Exec(t.Context(), "SELECT * FROM "+name); err != nil {
			t.Errorf("can't read %s: %v", name, err)
		}
	}
	for _, sql := range []string{
		`INSERT INTO clubs (id, name) VALUES ('x', 'x')`,
		`UPDATE articles SET title = 'x'`,
		`DELETE FROM article_links`,
		`TRUNCATE checks`,
		`CREATE TABLE x ()`,
		`SELECT * FROM cleaning_jobs`,
	} {
		var pg *pgconn.PgError
		if _, err := conn.Exec(t.Context(), sql); !errors.As(err, &pg) || pg.Code != "42501" {
			t.Errorf("%s: got %v, want a permission error", sql, err)
		}
	}
}
