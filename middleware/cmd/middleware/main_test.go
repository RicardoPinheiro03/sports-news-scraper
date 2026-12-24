package main

import (
	"bufio"
	"bytes"
	"cmp"
	"context"
	"crypto/rand"
	"encoding/json"
	"log/slog"
	"net"
	"net/url"
	"os"
	"os/exec"
	"strings"
	"syscall"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/store"
)

// asProgram makes the test binary run main, so that a test can send it a signal.
const asProgram = "TEST_RUN_MAIN"

func TestMain(m *testing.M) {
	if os.Getenv(asProgram) != "" {
		main()
		return
	}
	os.Exit(m.Run())
}

// settings point to port 1, where nothing listens.
func settings() map[string]string {
	return map[string]string{
		"RABBITMQ_URL": "amqp://user:hidden@127.0.0.1:1/", "DATABASE_URL": "postgres://user:hidden@127.0.0.1:1/db",
		"REDIS_URL": "redis://:hidden@127.0.0.1:1", "NORMALIZER_ADDR": "127.0.0.1:1",
		"S3_ENDPOINT": "http://127.0.0.1:1", "S3_ACCESS_KEY": "key", "S3_SECRET_KEY": "hidden",
		"HTTP_ADDR": "127.0.0.1:1",
	}
}

func call(t *testing.T, env map[string]string, args ...string) (code int, stdout, stderr string) {
	t.Helper()
	var out, errs bytes.Buffer
	getenv := func(name string) (string, bool) {
		value, ok := env[name]
		return value, ok
	}
	code = command(t.Context(), args, getenv, &out, &errs)
	if strings.Contains(out.String()+errs.String(), "hidden") {
		t.Errorf("the output has a password: %s%s", &out, &errs)
	}
	return code, out.String(), errs.String()
}

func TestUsage(t *testing.T) {
	for _, args := range [][]string{{"unknown"}, {"run", "more"}, {"--port"}, {""}} {
		if code, out, errs := call(t, nil, args...); code != exitUsage || out != "" || errs != usage {
			t.Errorf("%q: got %d, %q, %q", args, code, out, errs)
		}
	}
	for _, arg := range []string{"help", "-h", "--help"} {
		if code, out, errs := call(t, nil, arg); code != exitOK || out != usage || errs != "" {
			t.Errorf("%q: got %d, %q, %q", arg, code, out, errs)
		}
	}
}

func TestMissingSettings(t *testing.T) {
	for _, args := range [][]string{nil, {"run"}} {
		code, out, _ := call(t, nil, args...)
		var line map[string]any
		if err := json.Unmarshal([]byte(out), &line); err != nil {
			t.Fatalf("the log is not JSON: %q", out)
		}
		if problem, _ := line["error"].(string); code != exitError || !strings.Contains(problem, "DATABASE_URL is missing") {
			t.Errorf("%q: got %d, %s", args, code, out)
		}
	}
	if code, out, errs := call(t, nil, "retry-failed"); code != exitError || out != "" || !strings.Contains(errs, "DATABASE_URL is missing") {
		t.Errorf("retry-failed: got %d, %q, %q", code, out, errs)
	}
}

func TestCommandsWithoutServices(t *testing.T) {
	bad := settings()
	bad["HTTP_ADDR"] = "nonsense"
	for name, env := range map[string]map[string]string{"nothing runs": settings(), "bad address": bad} {
		if code, _, errs := call(t, env, "health"); code != exitError || errs == "" {
			t.Errorf("health, %s: got %d, %q", name, code, errs)
		}
	}
	if code, out, errs := call(t, settings(), "retry-failed"); code != exitError || out != "" || errs == "" {
		t.Errorf("retry-failed: got %d, %q, %q", code, out, errs)
	}
}

func TestRetryFailed(t *testing.T) {
	server := cmp.Or(os.Getenv("TEST_POSTGRES_URL"), "postgres://test:test@127.0.0.1:55432/test")
	admin, err := pgx.Connect(t.Context(), server)
	if err != nil {
		t.Fatalf("PostgreSQL for the tests is not reachable: %v", err)
	}
	defer func() { _ = admin.Close(context.Background()) }()
	name := "main_" + strings.ToLower(rand.Text())
	if _, err := admin.Exec(t.Context(), "CREATE DATABASE "+name); err != nil {
		t.Fatal(err)
	}
	defer func() {
		if _, err := admin.Exec(context.Background(), "DROP DATABASE "+name+" WITH (FORCE)"); err != nil {
			t.Error(err)
		}
	}()
	u, err := url.Parse(server)
	if err != nil {
		t.Fatal(err)
	}
	u.Path = "/" + name
	db, err := store.Open(t.Context(), u.String(), 1)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err := db.Migrate(t.Context()); err != nil {
		t.Fatal(err)
	}
	conn, err := pgx.Connect(t.Context(), u.String())
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close(context.Background()) }()
	if _, err := conn.Exec(t.Context(), `
		INSERT INTO articles (newspaper, title_raw, status, first_seen_at, updated_at)
		SELECT 'A Bola', 'Made-up', s, now(), now() FROM unnest(ARRAY['failed', 'failed', 'raw']) s`); err != nil {
		t.Fatal(err)
	}
	env := settings()
	env["DATABASE_URL"] = u.String()
	if code, out, errs := call(t, env, "retry-failed"); code != exitOK || out != "articles with a new try: 2\n" || errs != "" {
		t.Errorf("got %d, %q, %q", code, out, errs)
	}
}

func TestLogLevelAndTimes(t *testing.T) {
	var out bytes.Buffer
	log := newLog(&out, slog.LevelWarn)
	log.Info("quiet")
	log.Warn("loud", "next_try_in", 2*time.Second)
	if strings.Contains(out.String(), "quiet") || !strings.Contains(out.String(), `"next_try_in":"2s"`) {
		t.Errorf("got %s", &out)
	}
}

// The program runs without the other parts, writes only JSON, and ends well after a signal.
func TestSignal(t *testing.T) {
	for _, sig := range []syscall.Signal{syscall.SIGTERM, syscall.SIGINT} {
		t.Run(sig.String(), func(t *testing.T) {
			env := settings()
			env["HTTP_ADDR"] = freeAddress(t)
			ctx, cancel := context.WithTimeout(t.Context(), 30*time.Second)
			defer cancel()
			program := exec.CommandContext(ctx, os.Args[0])
			program.Env = append(os.Environ(), asProgram+"=1")
			for name, value := range env {
				program.Env = append(program.Env, name+"="+value)
			}
			var out, errs bytes.Buffer
			program.Stdout, program.Stderr = &out, &errs
			if err := program.Start(); err != nil {
				t.Fatal(err)
			}
			for {
				if code, _, _ := call(t, env, "health"); code == exitOK {
					break
				}
				if ctx.Err() != nil {
					t.Fatal("the program is never healthy")
				}
				time.Sleep(20 * time.Millisecond)
			}
			if err := program.Process.Signal(sig); err != nil {
				t.Fatal(err)
			}
			if err := program.Wait(); err != nil {
				t.Errorf("the program ended with %v", err)
			}
			if errs.Len() > 0 {
				t.Errorf("stderr has %q", &errs)
			}
			if strings.Contains(out.String(), "hidden") {
				t.Error("the log has a password")
			}
			lines := bufio.NewScanner(&out)
			for lines.Scan() {
				if !json.Valid(lines.Bytes()) {
					t.Errorf("not JSON: %q", lines.Text())
				}
			}
		})
	}
}

func freeAddress(t *testing.T) string {
	t.Helper()
	l, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = l.Close() }()
	return l.Addr().String()
}
