package ingest

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"log/slog"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/queue"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/textstore"
)

const (
	address = "https://www.abola.pt/noticias/exemplo"
	free    = `{"newspaper":"A Bola","website":"abola","url":"` + address + `","title_raw":"Um título","tags":["benfica"],` +
		`"seen_at":"2026-03-01T11:00:00Z","is_premium":false,"content_raw":"<p>Texto</p>"}`
	premium = `{"newspaper":"A Bola","website":"abola","url":"` + address + `","title_raw":"Um título","tags":["benfica"],` +
		`"seen_at":"2026-03-01T11:00:00Z","is_premium":true,"content_raw":"<p>Texto</p>"}`
)

var textKey = textstore.RawKey("abola", "<p>Texto</p>")

// fakes stands in for all parts around Ingest, and writes down the calls in order.
type fakes struct {
	calls []string
	logs  bytes.Buffer

	key    *string // of the row, when found
	found  bool
	result news.SaveResult

	keyErr, textErr, saveErr error

	saved    news.Raw
	savedKey *string
	check    news.Check
}

func (f *fakes) RawTextKey(_ context.Context, url string) (*string, bool, error) {
	f.calls = append(f.calls, "read key "+url)
	return f.key, f.found, f.keyErr
}

func (f *fakes) PutRaw(_ context.Context, website, content string) (string, error) {
	f.calls = append(f.calls, "save text")
	return textstore.RawKey(website, content), f.textErr
}

func (f *fakes) SaveRaw(_ context.Context, a news.Raw, key *string) (news.SaveResult, error) {
	f.calls = append(f.calls, "save row")
	f.saved, f.savedKey = a, key
	return f.result, f.saveErr
}

func (f *fakes) SaveCheck(_ context.Context, c news.Check) error {
	f.calls = append(f.calls, "save check")
	f.check = c
	return f.saveErr
}

func (f *fakes) ClubsChanged(_ context.Context, id int64) {
	f.calls = append(f.calls, fmt.Sprintf("announce %d", id))
}

func (f *fakes) Refill() { f.calls = append(f.calls, "refill") }

func (f *fakes) ingest() *Ingest {
	return New(f, f, f, func() { f.calls = append(f.calls, "wake cleaner") },
		func() time.Time { return time.Date(2026, 3, 1, 10, 0, 0, 0, time.UTC) },
		slog.New(slog.NewTextHandler(&f.logs, nil)))
}

func (f *fakes) want(t *testing.T, calls ...string) {
	t.Helper()
	if !slices.Equal(f.calls, calls) {
		t.Errorf("the calls are %q, want %q", f.calls, calls)
	}
}

func TestArticle(t *testing.T) {
	const readKey = "read key " + address
	other := textstore.RawKey("abola", "<p>Antes</p>")
	tests := map[string]struct {
		body  string
		fakes fakes
		key   *string
		calls []string
	}{
		"new": {free, fakes{result: news.SaveResult{ID: 7, NeedsCleaning: true}}, &textKey,
			[]string{readKey, "save text", "save row", "wake cleaner"}},
		"the same text again": {free, fakes{found: true, key: &textKey, result: news.SaveResult{ID: 7}}, &textKey,
			[]string{readKey, "save row"}},
		"a changed text": {free, fakes{found: true, key: &other, result: news.SaveResult{ID: 7, NeedsCleaning: true}}, &textKey,
			[]string{readKey, "save text", "save row", "wake cleaner"}},
		"known without a text": {free, fakes{found: true, result: news.SaveResult{ID: 7, NeedsCleaning: true}}, &textKey,
			[]string{readKey, "save text", "save row", "wake cleaner"}},
		"a new club": {free, fakes{found: true, key: &textKey, result: news.SaveResult{ID: 7, Announce: true}}, &textKey,
			[]string{readKey, "save row", "announce 7"}},
		"a new club and a new text": {free, fakes{found: true, key: &other, result: news.SaveResult{ID: 7, NeedsCleaning: true, Announce: true}}, &textKey,
			[]string{readKey, "save text", "save row", "wake cleaner", "announce 7"}},
		"free before, now premium": {premium, fakes{found: true, key: &textKey, result: news.SaveResult{ID: 7, NeedsCleaning: true, Announce: true}}, nil,
			[]string{"save row", "wake cleaner", "announce 7"}},
		"premium": {premium, fakes{result: news.SaveResult{ID: 7, NeedsCleaning: true}}, nil,
			[]string{"save row", "wake cleaner"}},
	}
	for name, tt := range tests {
		t.Run(name, func(t *testing.T) {
			f := &tt.fakes
			if err := f.ingest().Article(t.Context(), queue.Message{Body: []byte(tt.body)}); err != nil {
				t.Fatal(err)
			}
			f.want(t, tt.calls...)
			if (f.savedKey == nil) != (tt.key == nil) || tt.key != nil && *f.savedKey != *tt.key {
				t.Errorf("the row has the wrong key")
			}
			if f.saved.URL != address || !f.saved.SeenAt.Equal(time.Date(2026, 3, 1, 10, 0, 0, 0, time.UTC)) {
				t.Errorf("saved %+v", f.saved)
			}
			if log := f.logs.String(); strings.Contains(log, "título") || strings.Contains(log, "Texto") {
				t.Errorf("the log has text of the article: %s", log)
			}
		})
	}
}

func TestArticleErrors(t *testing.T) {
	away := errors.New("away")
	const readKey = "read key " + address
	tests := map[string]struct {
		body  string
		fakes fakes
		want  error
		calls []string
	}{
		"broken message":       {`{`, fakes{}, news.ErrRejected, nil},
		"database at the read": {free, fakes{keyErr: away}, away, []string{readKey}},
		"storage, so no row":   {free, fakes{textErr: away}, away, []string{readKey, "save text"}},
		"text too large":       {free, fakes{textErr: fmt.Errorf("save: %w", textstore.ErrTooLarge)}, news.ErrRejected, []string{readKey, "save text"}},
		// The row can be saved, so Redis needs a repair.
		"database at the save, so no message to others": {
			free, fakes{saveErr: away, result: news.SaveResult{ID: 7, NeedsCleaning: true, Announce: true}}, away,
			[]string{readKey, "save text", "save row", "refill"},
		},
	}
	for name, tt := range tests {
		t.Run(name, func(t *testing.T) {
			f := &tt.fakes
			if err := f.ingest().Article(t.Context(), queue.Message{Body: []byte(tt.body)}); !errors.Is(err, tt.want) {
				t.Errorf("got %v", err)
			}
			f.want(t, tt.calls...)
		})
	}
}

func TestCheck(t *testing.T) {
	const good = `{"website":"record","started_at":"2026-03-01T11:00:00Z","ended_at":"2026-03-01T11:01:00Z","found":3}`
	bad := strings.Replace(good, `"found":3`, `"error":"status 403"`, 1)

	f := &fakes{}
	if err := f.ingest().Check(t.Context(), queue.Message{Body: []byte(good)}); err != nil {
		t.Fatal(err)
	}
	f.want(t, "save check")
	if f.check.Website != "record" || f.check.Found != 3 || f.logs.Len() != 0 {
		t.Errorf("saved %+v, log %q", f.check, f.logs.String())
	}

	f = &fakes{}
	if err := f.ingest().Check(t.Context(), queue.Message{Body: []byte(bad)}); err != nil {
		t.Fatal(err)
	}
	f.want(t, "save check")
	if log := f.logs.String(); !strings.Contains(log, "level=WARN") || !strings.Contains(log, "website=record") || !strings.Contains(log, "status 403") {
		t.Errorf("the log is %q", log)
	}

	f = &fakes{}
	if err := f.ingest().Check(t.Context(), queue.Message{Body: []byte(`[]`)}); !errors.Is(err, news.ErrRejected) {
		t.Errorf("a broken message: %v", err)
	}
	f.want(t)

	f = &fakes{saveErr: errors.New("away")}
	if err := f.ingest().Check(t.Context(), queue.Message{Body: []byte(good)}); !errors.Is(err, f.saveErr) {
		t.Errorf("a stopped database: %v", err)
	}
}
