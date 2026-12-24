package config

import (
	"log/slog"
	"strings"
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/queue"
)

func env(values map[string]string) func(string) (string, bool) {
	return func(name string) (string, bool) {
		value, ok := values[name]
		return value, ok
	}
}

func required() map[string]string {
	return map[string]string{
		"RABBITMQ_URL": "amqp://rabbit", "DATABASE_URL": "postgres://db", "REDIS_URL": "redis://cache",
		"NORMALIZER_ADDR": "normalizer:50051", "S3_ENDPOINT": "http://s3", "S3_ACCESS_KEY": "access",
		"S3_SECRET_KEY": "secret",
	}
}

func TestDefaults(t *testing.T) {
	got, err := Load(env(required()))
	if err != nil {
		t.Fatal(err)
	}
	want := Config{
		RabbitMQURL: "amqp://rabbit", DatabaseURL: "postgres://db", RedisURL: "redis://cache",
		NormalizerAddr: "normalizer:50051", S3Endpoint: "http://s3", S3Region: "garage",
		S3Bucket: "articles", S3AccessKey: "access", S3SecretKey: "secret", HTTPAddr: ":8080",
		LogLevel: slog.LevelInfo, IngestWorkers: 4, CleanWorkers: 4, CleanAttempts: 5,
		NormalizerTimeout: 10 * time.Second, FeedSize: 500, ClubFeedSize: 100,
		Topology: queue.DefaultTopology(),
	}
	if got != want {
		t.Errorf("got  %+v\nwant %+v", got, want)
	}
}

func TestAllSettings(t *testing.T) {
	values := required()
	for name, value := range map[string]string{
		"S3_REGION": "eu", "S3_BUCKET": "texts", "HTTP_ADDR": "127.0.0.1:9000", "LOG_LEVEL": "debug",
		"INGEST_WORKERS": "1", "CLEAN_WORKERS": "2", "CLEAN_ATTEMPTS": "3", "NORMALIZER_TIMEOUT": "1500ms",
		"FEED_SIZE": "50", "CLUB_FEED_SIZE": "20",
	} {
		values[name] = value
	}
	got, err := Load(env(values))
	if err != nil {
		t.Fatal(err)
	}
	want, err := Load(env(required()))
	if err != nil {
		t.Fatal(err)
	}
	want.S3Region, want.S3Bucket, want.HTTPAddr, want.LogLevel = "eu", "texts", "127.0.0.1:9000", slog.LevelDebug
	want.IngestWorkers, want.CleanWorkers, want.CleanAttempts = 1, 2, 3
	want.NormalizerTimeout, want.FeedSize, want.ClubFeedSize = 1500*time.Millisecond, 50, 20
	if got != want {
		t.Errorf("got  %+v\nwant %+v", got, want)
	}
}

func TestEmptyMeansNotSet(t *testing.T) {
	values := required()
	values["S3_REGION"], values["FEED_SIZE"], values["REDIS_URL"] = "", "", ""
	_, err := Load(env(values))
	if err == nil || err.Error() != "bad settings: REDIS_URL is missing" {
		t.Errorf("got %v", err)
	}
}

func TestAllProblemsInOneError(t *testing.T) {
	_, err := Load(env(map[string]string{"FEED_SIZE": "many", "LOG_LEVEL": "loud"}))
	if err == nil {
		t.Fatal("no error")
	}
	for _, name := range []string{
		"RABBITMQ_URL", "DATABASE_URL", "REDIS_URL", "NORMALIZER_ADDR", "S3_ENDPOINT",
		"S3_ACCESS_KEY", "S3_SECRET_KEY", "FEED_SIZE", "LOG_LEVEL",
	} {
		if !strings.Contains(err.Error(), name) {
			t.Errorf("%s is not in the error: %v", name, err)
		}
	}
}

func TestBadValues(t *testing.T) {
	for name, bad := range map[string][]string{
		"INGEST_WORKERS":     {"0", "-1", "65", "1.5", "hidden"},
		"CLEAN_WORKERS":      {"0", "65"},
		"CLEAN_ATTEMPTS":     {"0", "101"},
		"FEED_SIZE":          {"0", "10001"},
		"CLUB_FEED_SIZE":     {"0", "10001"},
		"NORMALIZER_TIMEOUT": {"0s", "-1s", "10", "46s", "hidden"},
		"HTTP_ADDR":          {"8080", "localhost", ":http", ":0", ":65536", "hidden"},
		"LOG_LEVEL":          {"hidden"},
	} {
		for _, value := range bad {
			t.Run(name+"="+value, func(t *testing.T) {
				values := required()
				values[name] = value
				_, err := Load(env(values))
				if err == nil || !strings.Contains(err.Error(), name) {
					t.Errorf("got %v", err)
				}
				if err != nil && strings.Contains(err.Error(), "hidden") {
					t.Errorf("the error shows the value: %v", err)
				}
			})
		}
	}
}

func TestHTTPAddrNeedsNoOtherSetting(t *testing.T) {
	if got, err := HTTPAddr(env(nil)); got != ":8080" || err != nil {
		t.Errorf("got %q, %v", got, err)
	}
	if got, err := HTTPAddr(env(map[string]string{"HTTP_ADDR": ":9000"})); got != ":9000" || err != nil {
		t.Errorf("got %q, %v", got, err)
	}
	if _, err := HTTPAddr(env(map[string]string{"HTTP_ADDR": "bad"})); err == nil {
		t.Error("no error for a bad address")
	}
}
