// Package config reads the settings of the middleware from environment variables.
package config

import (
	"errors"
	"fmt"
	"log/slog"
	"net"
	"strconv"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/queue"
)

const (
	defaultHTTPAddr = ":8080"

	// A job of the cleaner has 60 seconds in total, so a call must be shorter.
	maxNormalizerTimeout = 45 * time.Second
)

// Config has all settings. It contains secrets, so never log it.
type Config struct {
	RabbitMQURL    string
	DatabaseURL    string
	RedisURL       string
	NormalizerAddr string

	S3Endpoint  string
	S3Region    string
	S3Bucket    string
	S3AccessKey string
	S3SecretKey string

	HTTPAddr string
	LogLevel slog.Level

	IngestWorkers     int
	CleanWorkers      int
	CleanAttempts     int
	NormalizerTimeout time.Duration
	FeedSize          int
	ClubFeedSize      int

	// These are not environment variables, because only the tests change them. For a time,
	// zero means the default of the package that uses it.

	Topology      queue.Topology
	RedisPrefix   string        // empty means the default of contracts/storage
	CleanLease    time.Duration // how long a cleaning job belongs to one worker
	CleanPoll     time.Duration // between two looks for a cleaning job
	CacheInterval time.Duration // between two looks at Redis
	DatabaseLimit time.Duration // for one call of the database
}

// Load reads the settings. An empty variable counts as not set. The error has all problems,
// but never a value, because a value can be a secret.
func Load(getenv func(string) (string, bool)) (Config, error) {
	r := reader{getenv: getenv}
	cfg := Config{
		RabbitMQURL:       r.required("RABBITMQ_URL"),
		DatabaseURL:       r.required("DATABASE_URL"),
		RedisURL:          r.required("REDIS_URL"),
		NormalizerAddr:    r.required("NORMALIZER_ADDR"),
		S3Endpoint:        r.required("S3_ENDPOINT"),
		S3Region:          r.text("S3_REGION", "garage"),
		S3Bucket:          r.text("S3_BUCKET", "articles"),
		S3AccessKey:       r.required("S3_ACCESS_KEY"),
		S3SecretKey:       r.required("S3_SECRET_KEY"),
		HTTPAddr:          r.address("HTTP_ADDR", defaultHTTPAddr),
		LogLevel:          r.level("LOG_LEVEL", slog.LevelInfo),
		IngestWorkers:     r.number("INGEST_WORKERS", 4, 64),
		CleanWorkers:      r.number("CLEAN_WORKERS", 4, 64),
		CleanAttempts:     r.number("CLEAN_ATTEMPTS", 5, 100),
		NormalizerTimeout: r.duration("NORMALIZER_TIMEOUT", 10*time.Second, maxNormalizerTimeout),
		FeedSize:          r.number("FEED_SIZE", 500, 10_000),
		ClubFeedSize:      r.number("CLUB_FEED_SIZE", 100, 10_000),
		Topology:          queue.DefaultTopology(),
	}
	if len(r.problems) > 0 {
		return Config{}, fmt.Errorf("bad settings: %w", errors.Join(r.problems...))
	}
	return cfg, nil
}

// HTTPAddr reads only the address of the health server, for the command "health".
func HTTPAddr(getenv func(string) (string, bool)) (string, error) {
	r := reader{getenv: getenv}
	return r.address("HTTP_ADDR", defaultHTTPAddr), errors.Join(r.problems...)
}

// reader collects the problems, so that the owner sees all of them at once.
type reader struct {
	getenv   func(string) (string, bool)
	problems []error
}

func (r *reader) fail(name, problem string) {
	r.problems = append(r.problems, fmt.Errorf("%s %s", name, problem))
}

func (r *reader) text(name, fallback string) string {
	if value, _ := r.getenv(name); value != "" {
		return value
	}
	return fallback
}

func (r *reader) required(name string) string {
	value := r.text(name, "")
	if value == "" {
		r.fail(name, "is missing")
	}
	return value
}

func (r *reader) number(name string, fallback, highest int) int {
	n, err := strconv.Atoi(r.text(name, strconv.Itoa(fallback)))
	if err != nil || n < 1 || n > highest {
		r.fail(name, fmt.Sprintf("is not a number from 1 to %d", highest))
	}
	return n
}

func (r *reader) duration(name string, fallback, longest time.Duration) time.Duration {
	d, err := time.ParseDuration(r.text(name, fallback.String()))
	if err != nil || d <= 0 || d > longest {
		r.fail(name, fmt.Sprintf("is not a time up to %s, for example 10s", longest))
	}
	return d
}

func (r *reader) address(name, fallback string) string {
	addr := r.text(name, fallback)
	_, port, err := net.SplitHostPort(addr)
	if n, portErr := strconv.Atoi(port); err != nil || portErr != nil || n < 1 || n > 65535 {
		r.fail(name, "is not an address with a port, for example :8080")
	}
	return addr
}

func (r *reader) level(name string, fallback slog.Level) slog.Level {
	level := fallback
	if err := level.UnmarshalText([]byte(r.text(name, fallback.String()))); err != nil {
		r.fail(name, "is not debug, info, warn or error")
	}
	return level
}
