package textstore

import (
	"cmp"
	"context"
	"crypto/rand"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"reflect"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/aws/aws-sdk-go-v2/service/s3"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

func testConfig() Config {
	return Config{
		Endpoint:  cmp.Or(os.Getenv("TEST_S3_ENDPOINT"), "http://127.0.0.1:53900"),
		Region:    "garage",
		Bucket:    "articles",
		AccessKey: "GK000000000000000000000001",
		SecretKey: "0000000000000000000000000000000000000000000000000000000000000001",
	}
}

func open(t *testing.T, cfg Config) *Store {
	t.Helper()
	s, err := New(cfg)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

// folder is a website name that only this test uses. Its objects are deleted at the end.
func folder(t *testing.T, s *Store) string {
	t.Helper()
	name := "test-" + strings.ToLower(rand.Text())
	t.Cleanup(func() {
		ctx := context.WithoutCancel(t.Context())
		prefix := name + "/"
		list, err := s.client.ListObjectsV2(ctx, &s3.ListObjectsV2Input{Bucket: &s.bucket, Prefix: &prefix})
		if err != nil {
			t.Errorf("list the test objects: %v", err)
			return
		}
		for _, o := range list.Contents {
			if _, err := s.client.DeleteObject(ctx, &s3.DeleteObjectInput{Bucket: &s.bucket, Key: o.Key}); err != nil {
				t.Errorf("delete a test object: %v", err)
			}
		}
	})
	return name
}

func contentType(t *testing.T, s *Store, key string) string {
	t.Helper()
	head, err := s.client.HeadObject(t.Context(), &s3.HeadObjectInput{Bucket: &s.bucket, Key: &key})
	if err != nil {
		t.Fatal(err)
	}
	return *head.ContentType
}

func TestRawKey(t *testing.T) {
	const want = "abola/raw/2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
	if got := RawKey("abola", "hello"); got != want {
		t.Errorf("got %s", got)
	}
}

func TestRawText(t *testing.T) {
	s := open(t, testConfig())
	website := folder(t, s)
	for name, content := range map[string]string{
		"short": "<p>Olá &amp; adeus</p>\n",
		"large": strings.Repeat("<p>ação</p>", 400_000),
	} {
		t.Run(name, func(t *testing.T) {
			for range 2 { // the second time is a message that arrives again
				key, err := s.PutRaw(t.Context(), website, content)
				if err != nil {
					t.Fatal(err)
				}
				if key != RawKey(website, content) {
					t.Errorf("the key is %s", key)
				}
				if got, err := s.GetRaw(t.Context(), key); err != nil || got != content {
					t.Errorf("read other text back, %v", err)
				}
				if got := contentType(t, s, key); got != "text/plain; charset=utf-8" {
					t.Errorf("content type %q", got)
				}
			}
		})
	}
}

func TestCleanTextInTheStorage(t *testing.T) {
	s := open(t, testConfig())
	key, err := s.PutClean(t.Context(), folder(t, s), sample)
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(key, "/clean/") {
		t.Errorf("the key is %s", key)
	}
	got, err := s.GetClean(t.Context(), key)
	if err != nil || !reflect.DeepEqual(got, sample) {
		t.Errorf("got %+v, %v", got, err)
	}
	if got := contentType(t, s, key); got != "application/json" {
		t.Errorf("content type %q", got)
	}
	if _, err := s.GetRaw(t.Context(), key); err == nil {
		t.Error("GetRaw reads a clean text")
	}
}

func TestMissingText(t *testing.T) {
	s := open(t, testConfig())
	website := folder(t, s)
	if _, err := s.GetRaw(t.Context(), RawKey(website, "never saved")); !errors.Is(err, ErrNotFound) {
		t.Errorf("raw: %v", err)
	}
	if _, err := s.GetClean(t.Context(), key(website, cleanKind, nil)); !errors.Is(err, ErrNotFound) {
		t.Errorf("clean: %v", err)
	}
}

func TestMissingBucketIsNotAMissingText(t *testing.T) {
	cfg := testConfig()
	cfg.Bucket = "other"
	if _, err := open(t, cfg).GetRaw(t.Context(), RawKey("abola", "x")); err == nil || errors.Is(err, ErrNotFound) || errors.Is(err, ErrCorrupt) {
		t.Errorf("got %v", err)
	}
}

func TestWrongHash(t *testing.T) {
	s := open(t, testConfig())
	key := RawKey(folder(t, s), "the first text")
	_, err := s.client.PutObject(t.Context(), &s3.PutObjectInput{
		Bucket: &s.bucket, Key: &key, Body: strings.NewReader("another text"),
	})
	if err != nil {
		t.Fatal(err)
	}
	if got, err := s.GetRaw(t.Context(), key); !errors.Is(err, ErrCorrupt) || errors.Is(err, ErrNotFound) || got != "" {
		t.Errorf("got %q, %v", got, err)
	}
}

func TestCleanObjectWithAnotherFormat(t *testing.T) {
	s := open(t, testConfig())
	website := folder(t, s)
	for name, data := range map[string]string{
		"not JSON":        `{"version":1,`,
		"another version": `{"version":2,"blocks":[]}`,
		"unknown block":   `{"version":1,"blocks":[{"type":"video"}]}`,
	} {
		t.Run(name, func(t *testing.T) {
			k, err := s.put(t.Context(), website, cleanKind, "application/json", []byte(data))
			if err != nil {
				t.Fatal(err)
			}
			if _, err := s.GetClean(t.Context(), k); !errors.Is(err, ErrCorrupt) {
				t.Errorf("got %v", err)
			}
		})
	}
}

func TestBadKeysAndTextsMakeNoRequest(t *testing.T) {
	cfg := testConfig()
	cfg.Endpoint = "http://127.0.0.1:1"
	s := open(t, cfg)
	for _, k := range []string{"", "abola/raw/abc", "../raw/" + strings.Repeat("a", 64), "abola/raw/" + strings.Repeat("a", 64) + "/x"} {
		if _, err := s.GetRaw(t.Context(), k); err == nil || !strings.Contains(err.Error(), "not the key") {
			t.Errorf("key %q: %v", k, err)
		}
	}
	for _, website := range []string{"", "..", "a/b", "ABola"} {
		if _, err := s.PutRaw(t.Context(), website, "x"); err == nil || !strings.Contains(err.Error(), "folder") {
			t.Errorf("website %q: %v", website, err)
		}
	}
	if _, err := s.PutRaw(t.Context(), "abola", strings.Repeat("a", maxObjectSize+1)); !errors.Is(err, ErrTooLarge) {
		t.Errorf("too large raw text: %v", err)
	}
	if _, err := s.PutClean(t.Context(), "abola", []news.Block{{Type: news.Paragraph, Text: strings.Repeat("a", maxObjectSize)}}); !errors.Is(err, ErrTooLarge) {
		t.Errorf("too large clean text: %v", err)
	}
	if _, err := s.PutClean(t.Context(), "abola", []news.Block{{Type: "video"}}); err == nil {
		t.Error("an unknown block was saved")
	}
}

// fake returns a store that talks to a small server instead of the storage.
func fake(t *testing.T, timeout time.Duration, h http.HandlerFunc) *Store {
	t.Helper()
	server := httptest.NewServer(h)
	t.Cleanup(server.Close)
	cfg := testConfig()
	cfg.Endpoint = server.URL
	s, err := newStore(cfg, timeout)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func TestTooLargeObject(t *testing.T) {
	s := fake(t, requestTimeout, func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write(make([]byte, maxObjectSize+1))
	})
	if _, err := s.GetRaw(t.Context(), RawKey("abola", "x")); !errors.Is(err, ErrCorrupt) || !strings.Contains(err.Error(), "more than") {
		t.Errorf("got %v", err)
	}
}

func TestServerErrorIsTriedThreeTimes(t *testing.T) {
	var requests atomic.Int32
	s := fake(t, requestTimeout, func(w http.ResponseWriter, _ *http.Request) {
		requests.Add(1)
		w.WriteHeader(http.StatusServiceUnavailable)
	})
	if _, err := s.PutRaw(t.Context(), "abola", "x"); err == nil {
		t.Error("want an error")
	}
	if n := requests.Load(); n != maxAttempts {
		t.Errorf("%d requests", n)
	}
}

func TestServerErrorThenSuccess(t *testing.T) {
	var requests atomic.Int32
	s := fake(t, requestTimeout, func(w http.ResponseWriter, _ *http.Request) {
		if requests.Add(1) == 1 {
			w.WriteHeader(http.StatusInternalServerError)
		}
	})
	if _, err := s.PutRaw(t.Context(), "abola", "x"); err != nil {
		t.Error(err)
	}
}

func TestASlowStorageHitsTheTimeLimit(t *testing.T) {
	s := fake(t, 20*time.Millisecond, func(_ http.ResponseWriter, r *http.Request) { <-r.Context().Done() })
	if _, err := s.GetRaw(t.Context(), RawKey("abola", "x")); err == nil || errors.Is(err, ErrNotFound) || errors.Is(err, ErrCorrupt) {
		t.Errorf("got %v", err)
	}
}

func TestStoppedStorage(t *testing.T) {
	cfg := testConfig()
	cfg.Endpoint = "http://127.0.0.1:1"
	if _, err := open(t, cfg).PutRaw(t.Context(), "abola", "the words"); err == nil || strings.Contains(err.Error(), "words") {
		t.Errorf("got %v", err)
	}
}

func TestBadConfig(t *testing.T) {
	for name, change := range map[string]func(*Config){
		"no endpoint":     func(c *Config) { c.Endpoint = "" },
		"no scheme":       func(c *Config) { c.Endpoint = "garage:3900" },
		"broken endpoint": func(c *Config) { c.Endpoint = "http://user:hidden@[" },
		"no region":       func(c *Config) { c.Region = "" },
		"no bucket":       func(c *Config) { c.Bucket = "" },
		"no access key":   func(c *Config) { c.AccessKey = "" },
		"no secret key":   func(c *Config) { c.SecretKey = "" },
	} {
		t.Run(name, func(t *testing.T) {
			cfg := testConfig()
			change(&cfg)
			_, err := New(cfg)
			if err == nil {
				t.Fatal("want an error")
			}
			if strings.Contains(err.Error(), "hidden") {
				t.Errorf("the error shows the password: %v", err)
			}
		})
	}
}
