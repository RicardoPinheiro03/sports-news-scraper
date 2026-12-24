// Package app joins all parts of the middleware into one running program.
package app

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/cache"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/cleaner"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/config"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/health"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/ingest"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizer"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/publish"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/queue"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/store"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/textstore"
)

const (
	firstDelay = time.Second // between two tries to reach the database. It doubles each time
	maxDelay   = 30 * time.Second
	retryLimit = time.Minute // for the command retry-failed
	closeLimit = time.Second

	// Connections to the database: publish.fill uses 8, the check reports use 1, and /readyz
	// needs one too. Each worker uses one more.
	otherConns = 10
)

// Run is the whole middleware. It returns nil after ctx is cancelled, at most 25 seconds
// later. An error means that a part stopped by itself, so the program must start again.
func Run(ctx context.Context, cfg config.Config, log *slog.Logger) error {
	listener, err := (&net.ListenConfig{}).Listen(ctx, "tcp", cfg.HTTPAddr)
	if err != nil {
		return fmt.Errorf("start the health server: %w", err)
	}
	return run(ctx, cfg, log, listener)
}

func run(ctx context.Context, cfg config.Config, log *slog.Logger, listener net.Listener) error {
	defer func() { _ = listener.Close() }() // when connect fails
	c, err := connect(ctx, cfg)
	if err != nil {
		return err
	}
	defer c.close()

	publisher := publish.New(c.db, c.texts, c.cache, publish.Options{
		FeedSize: cfg.FeedSize, ClubSize: cfg.ClubFeedSize, Interval: cfg.CacheInterval,
		IsMissing: isMissing,
	}, time.Now, log)
	clean := cleaner.New(c.db, c.texts, c.normalizer, publisher, cleaner.Options{
		Workers: cfg.CleanWorkers, MaxAttempts: cfg.CleanAttempts,
		Lease: cfg.CleanLease, Poll: cfg.CleanPoll, IsMissing: isMissing, IsTooLarge: isTooLarge,
	}, log)
	in := ingest.New(c.db, c.texts, publisher, clean.Wake, time.Now, log)
	consumer, err := queue.New(cfg.RabbitMQURL, cfg.Topology,
		queue.Handlers{Article: in.Article, Check: in.Check}, cfg.IngestWorkers, log)
	if err != nil {
		return err
	}

	server := &http.Server{
		Handler: health.Handler(
			health.Check{Name: "postgresql", Run: c.db.Ping},
			health.Check{Name: "rabbitmq", Run: func(context.Context) error {
				if !consumer.Connected() {
					return errors.New("not connected")
				}
				return nil
			}},
			health.Check{Name: "redis", Optional: true, Run: c.cache.Ping},
		),
		ReadHeaderTimeout: 5 * time.Second,
		ReadTimeout:       5 * time.Second,
		WriteTimeout:      10 * time.Second,
		ErrorLog:          slog.NewLogLogger(log.Handler(), slog.LevelWarn),
	}

	log.Info("the middleware starts", "health_address", listener.Addr().String())
	sup, ctx := newSupervisor(ctx, log)
	defer sup.stop(sup.start("health server", func(ctx context.Context) error {
		return serve(ctx, server, listener)
	}))
	if migrate(ctx, c.db.Migrate, log) {
		parts := []*part{
			sup.start("consumer", consumer.Run),
			sup.start("cleaner", clean.Run),
			sup.start("publisher", publisher.Run),
		}
		<-ctx.Done()
		log.Info("the middleware stops")
		// In this order, so that a message that is already here can be finished.
		sup.stop(parts...)
	}
	return sup.err()
}

// RetryFailed gives all articles with the status "failed" a new try, and says how many.
func RetryFailed(ctx context.Context, cfg config.Config) (int, error) {
	ctx, cancel := context.WithTimeout(ctx, retryLimit)
	defer cancel()
	db, err := store.Open(ctx, cfg.DatabaseURL, 1)
	if err != nil {
		return 0, err
	}
	defer db.Close()
	return db.RetryFailed(ctx)
}

func isMissing(err error) bool {
	return errors.Is(err, textstore.ErrNotFound) || errors.Is(err, textstore.ErrCorrupt)
}

func isTooLarge(err error) bool { return errors.Is(err, textstore.ErrTooLarge) }

// clients are the connections to the other parts.
type clients struct {
	db         *store.Store
	texts      *textstore.Store
	cache      *cache.Cache
	normalizer *normalizer.Client
}

// connect only checks the settings. The connections open at their first use, so the
// middleware can start before the other parts.
func connect(ctx context.Context, cfg config.Config) (*clients, error) {
	var c clients
	var err error
	if c.texts, err = textstore.New(textstore.Config{
		Endpoint: cfg.S3Endpoint, Region: cfg.S3Region, Bucket: cfg.S3Bucket,
		AccessKey: cfg.S3AccessKey, SecretKey: cfg.S3SecretKey,
	}); err != nil {
		return nil, err
	}
	// The pool belongs to run, which closes it. A stop must not break the running queries.
	c.db, err = store.Open(context.WithoutCancel(ctx), cfg.DatabaseURL, cfg.IngestWorkers+cfg.CleanWorkers+otherConns)
	if err != nil {
		return nil, err
	}
	if cfg.DatabaseLimit > 0 {
		c.db.SetCallLimit(cfg.DatabaseLimit)
	}
	if c.cache, err = cache.New(cfg.RedisURL, cache.Options{
		Prefix: cfg.RedisPrefix, FeedSize: cfg.FeedSize, ClubSize: cfg.ClubFeedSize,
		Marshal: textstore.MarshalBlocks,
	}); err != nil {
		c.close()
		return nil, err
	}
	if c.normalizer, err = normalizer.New(cfg.NormalizerAddr, cfg.NormalizerTimeout); err != nil {
		c.close()
		return nil, err
	}
	return &c, nil
}

// close ends the connections. It does not wait long for a part that did not stop in time.
func (c *clients) close() {
	if c.normalizer != nil {
		_ = c.normalizer.Close()
	}
	if c.cache != nil {
		_ = c.cache.Close()
	}
	closed := make(chan struct{})
	go func() {
		c.db.Close() // waits until all connections are given back
		close(closed)
	}()
	select {
	case <-closed:
	case <-time.After(closeLimit):
	}
}

func serve(ctx context.Context, server *http.Server, listener net.Listener) error {
	defer context.AfterFunc(ctx, func() { _ = server.Close() })()
	err := server.Serve(listener)
	if ctx.Err() != nil {
		return nil
	}
	return err
}

// migrate tries until the tables are there, because the database can start later than the
// middleware. It returns false when ctx ends first.
func migrate(ctx context.Context, try func(context.Context) error, log *slog.Logger) bool {
	for delay := firstDelay; ; delay = min(2*delay, maxDelay) {
		err := try(ctx)
		if ctx.Err() != nil {
			return false
		}
		if err == nil {
			return true
		}
		log.Error("the database is not ready", "error", err, "next_try_in", delay)
		select {
		case <-ctx.Done():
			return false
		case <-time.After(delay):
		}
	}
}
