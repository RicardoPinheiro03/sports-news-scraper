package store

import (
	"context"
	"embed"
	"fmt"
	"io/fs"
	"strconv"
	"strings"

	"github.com/jackc/pgx/v5"
)

//go:embed migrations/*.sql
var migrationFiles embed.FS

// Migrate brings the tables to the newest version. Many pods can call it at the same time.
// A pod that waits too long for the migration of another one gets a temporary error, and
// must try again.
func (s *Store) Migrate(ctx context.Context) error {
	files, err := fs.Sub(migrationFiles, "migrations")
	if err != nil {
		return fmt.Errorf("read the migrations: %w", err)
	}
	return s.migrate(ctx, files)
}

// migrate runs the files that are not in schema_migrations yet, in the order of their
// numbers. A file name is "<number>_<name>.sql".
func (s *Store) migrate(ctx context.Context, files fs.FS) (err error) {
	ctx, end := s.limit(ctx, s.migrateLimit)
	defer end(&err)
	names, err := fs.Glob(files, "*.sql") // sorted
	if err != nil {
		return fmt.Errorf("list the migrations: %w", err)
	}
	conn, err := s.lockMigrations(ctx)
	if err != nil {
		return err
	}
	defer closeConn(ctx, conn)

	if _, err := conn.Exec(ctx, `
		CREATE TABLE IF NOT EXISTS schema_migrations (
			version    integer PRIMARY KEY,
			applied_at timestamptz NOT NULL DEFAULT now()
		)`); err != nil {
		return fmt.Errorf("create schema_migrations: %w", err)
	}
	for _, name := range names {
		if err := runMigration(ctx, conn, files, name); err != nil {
			return fmt.Errorf("migration %s: %w", name, err)
		}
	}
	return nil
}

// lockMigrations gives a connection that holds the lock. Only a script may take long, so this
// has the limit of a normal call.
func (s *Store) lockMigrations(ctx context.Context) (_ *pgx.Conn, err error) {
	ctx, end := s.limit(ctx, s.callLimit)
	defer end(&err)
	pooled, err := s.pool.Acquire(ctx)
	if err != nil {
		return nil, fmt.Errorf("migrate: %w", err)
	}
	// The lock belongs to the connection. Closing it always frees the lock, also after an error.
	conn := pooled.Hijack()
	if _, err := conn.Exec(ctx, `SELECT pg_advisory_lock($1, 0)`, int32(lockMigration)); err != nil {
		closeConn(ctx, conn)
		return nil, fmt.Errorf("lock the migrations: %w", err)
	}
	return conn, nil
}

func closeConn(ctx context.Context, conn *pgx.Conn) {
	ctx, cancel := context.WithTimeout(context.WithoutCancel(ctx), closeLimit)
	defer cancel()
	_ = conn.Close(ctx)
}

func runMigration(ctx context.Context, conn *pgx.Conn, files fs.FS, name string) error {
	number, _, _ := strings.Cut(name, "_")
	version, err := strconv.Atoi(number)
	if err != nil {
		return fmt.Errorf("the name does not start with a number: %w", err)
	}
	script, err := fs.ReadFile(files, name)
	if err != nil {
		return err
	}
	return pgx.BeginFunc(ctx, conn, func(tx pgx.Tx) error {
		tag, err := tx.Exec(ctx, `
			INSERT INTO schema_migrations (version) VALUES ($1) ON CONFLICT DO NOTHING`, version)
		if err != nil || tag.RowsAffected() == 0 {
			return err
		}
		// A migration of a large table can be slow. The setting ends with the transaction.
		if _, err := tx.Exec(ctx, `SET LOCAL statement_timeout = 0`); err != nil {
			return err
		}
		_, err = tx.Exec(ctx, string(script))
		return err
	})
}
