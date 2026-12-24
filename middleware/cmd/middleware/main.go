// Command middleware receives the scraped news, removes duplicates and saves them.
package main

import (
	"context"
	"fmt"
	"io"
	"log/slog"
	"os"
	"os/signal"
	"syscall"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/app"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/config"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/health"
)

const usage = `Usage: middleware [command]

Commands:
  run           receive, clean and publish the news (the default)
  health        check that the middleware on this computer runs
  retry-failed  give all failed articles a new try

The settings are environment variables, see README.md.
`

const (
	exitOK = iota
	exitError
	exitUsage
)

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	context.AfterFunc(ctx, stop) // a second signal ends the program at once
	os.Exit(command(ctx, os.Args[1:], os.LookupEnv, os.Stdout, os.Stderr))
}

func command(ctx context.Context, args []string, getenv func(string) (string, bool), stdout, stderr io.Writer) int {
	name := "run"
	if len(args) > 0 {
		name = args[0]
	}
	if len(args) > 1 {
		name = "" // no command has arguments
	}
	var err error
	switch name {
	case "run":
		return run(ctx, getenv, stdout)
	case "health":
		err = checkHealth(ctx, getenv)
	case "retry-failed":
		err = retryFailed(ctx, getenv, stdout)
	case "help", "-h", "--help":
		_, _ = io.WriteString(stdout, usage)
	default:
		_, _ = io.WriteString(stderr, usage)
		return exitUsage
	}
	if err != nil {
		_, _ = fmt.Fprintln(stderr, "middleware:", err)
		return exitError
	}
	return exitOK
}

// run writes only JSON lines, also for its errors.
func run(ctx context.Context, getenv func(string) (string, bool), stdout io.Writer) int {
	cfg, err := config.Load(getenv)
	log := newLog(stdout, cfg.LogLevel)
	if err == nil {
		err = app.Run(ctx, cfg, log)
	}
	if err != nil {
		log.Error("the middleware ended with an error", "error", err)
		return exitError
	}
	return exitOK
}

func newLog(w io.Writer, level slog.Level) *slog.Logger {
	return slog.New(slog.NewJSONHandler(w, &slog.HandlerOptions{
		Level: level,
		ReplaceAttr: func(_ []string, a slog.Attr) slog.Attr {
			if a.Value.Kind() == slog.KindDuration {
				return slog.String(a.Key, a.Value.Duration().String()) // "2s", not nanoseconds
			}
			return a
		},
	}))
}

func checkHealth(ctx context.Context, getenv func(string) (string, bool)) error {
	addr, err := config.HTTPAddr(getenv)
	if err != nil {
		return err
	}
	return health.Ask(ctx, addr)
}

func retryFailed(ctx context.Context, getenv func(string) (string, bool), stdout io.Writer) error {
	cfg, err := config.Load(getenv)
	if err != nil {
		return err
	}
	n, err := app.RetryFailed(ctx, cfg)
	if err != nil {
		return err
	}
	_, err = fmt.Fprintf(stdout, "articles with a new try: %d\n", n)
	return err
}
