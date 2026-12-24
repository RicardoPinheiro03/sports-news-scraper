package publish_test

import (
	"bytes"
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"maps"
	"math/rand/v2"
	"os"
	"reflect"
	"slices"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"

	"github.com/redis/go-redis/v9"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/cache"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/publish"
)

var (
	errAway    = errors.New("away")
	errMissing = errors.New("missing")
)

// world has fakes of the database, the article storage and Redis.
type world struct {
	mu       sync.Mutex
	articles map[int64]news.Visible // the database
	unlisted []int64                // articles that are too old for CachedIDs
	textErr  map[string]error       // the article storage
	cards    map[int64][]news.Block // Redis
	ready    bool
	events   []cache.Event
	fills    int    // calls of CachedIDs
	runID    string // changes when Redis starts again
	// movedDown is the answer of Put.
	movedDown bool
	log       bytes.Buffer

	dbErr, cacheErr, publishErr error
	onPut                       func(id int64) // called without the lock
}

func newWorld(ids ...int64) *world {
	w := &world{articles: map[int64]news.Visible{}, textErr: map[string]error{}, cards: map[int64][]news.Block{}, runID: "run 1"}
	for _, id := range ids {
		key := fmt.Sprint("abola/clean/", id)
		w.articles[id] = news.Visible{ID: id, Title: "SECRET", CleanTextKey: &key}
	}
	return w
}

func (w *world) set(f func()) {
	w.mu.Lock()
	defer w.mu.Unlock()
	f()
}

func (w *world) Write(p []byte) (int, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.log.Write(p)
}

func (w *world) WithVisible(ctx context.Context, id int64, f func(context.Context, *news.Visible) error) error {
	w.mu.Lock()
	err := errors.Join(ctx.Err(), w.dbErr)
	a, ok := w.articles[id]
	w.mu.Unlock()
	if err != nil {
		return err
	}
	if !ok {
		return f(ctx, nil)
	}
	return f(ctx, &a)
}

func (w *world) CachedIDs(context.Context, int, int) ([]int64, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.fills++
	ids := slices.Collect(maps.Keys(w.articles))
	return slices.DeleteFunc(ids, func(id int64) bool { return slices.Contains(w.unlisted, id) }), w.dbErr
}

func (w *world) GetClean(_ context.Context, key string) ([]news.Block, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return []news.Block{{Type: news.Paragraph, Text: key}}, cmp.Or(w.textErr[key], w.textErr["all"])
}

func (w *world) Put(ctx context.Context, a news.Visible, blocks []news.Block) (bool, error) {
	if w.onPut != nil {
		w.onPut(a.ID)
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	if err := errors.Join(ctx.Err(), w.cacheErr); err != nil {
		return false, err
	}
	w.cards[a.ID] = blocks
	return w.movedDown, nil
}

func (w *world) RunID(context.Context) (string, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.runID, w.cacheErr
}

func (w *world) Remove(_ context.Context, id int64) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.cacheErr == nil {
		delete(w.cards, id)
	}
	return w.cacheErr
}

func (w *world) Ready(context.Context) (bool, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.ready, w.cacheErr
}

func (w *world) setReady(ready bool) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if w.cacheErr == nil {
		w.ready = ready
	}
	return w.cacheErr
}

func (w *world) SetReady(context.Context, time.Time) error { return w.setReady(true) }
func (w *world) ClearReady(ctx context.Context) error {
	return errors.Join(ctx.Err(), w.setReady(false))
}

func (w *world) IDs(context.Context) ([]int64, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return slices.Collect(maps.Keys(w.cards)), w.cacheErr
}

func (w *world) Publish(_ context.Context, e cache.Event) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if err := errors.Join(w.cacheErr, w.publishErr); err != nil {
		return err
	}
	w.events = append(w.events, e)
	return nil
}

func (w *world) publisher() *publish.Publisher {
	return publish.New(w, w, w, publish.Options{IsMissing: func(err error) bool { return errors.Is(err, errMissing) }},
		time.Now, slog.New(slog.NewTextHandler(w, nil)))
}

func (w *world) start(t *testing.T) (p *publish.Publisher, stop func()) {
	p = w.publisher()
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error)
	go func() { done <- p.Run(ctx) }()
	synctest.Wait()
	return p, func() {
		t.Helper()
		cancel()
		if err := <-done; err != nil {
			t.Error(err)
		}
		if strings.Contains(w.log.String(), "SECRET") {
			t.Error("the log has a title")
		}
	}
}

func (w *world) check(t *testing.T, ready bool, ids ...int64) {
	t.Helper()
	w.set(func() {
		if got := slices.Sorted(maps.Keys(w.cards)); !slices.Equal(got, ids) || w.ready != ready {
			t.Errorf("Redis has %v, ready %v, want %v, %v", got, w.ready, ids, ready)
		}
	})
}

func (w *world) wantEvents(t *testing.T, want ...cache.Event) {
	t.Helper()
	w.set(func() {
		if !slices.Equal(w.events, want) {
			t.Errorf("events = %v, want %v", w.events, want)
		}
		w.events = nil
	})
}

var reset = cache.Event{Type: cache.EventReset}

func TestCompleted(t *testing.T) {
	for name, tt := range map[string]struct {
		result news.CompleteResult
		cards  []int64
		events []cache.Event
	}{
		"new":        {news.CompleteResult{VisibleID: 1, New: true}, []int64{1}, []cache.Event{{Type: cache.EventNew, ID: 1}}},
		"changed":    {news.CompleteResult{VisibleID: 1, Changed: true}, []int64{1}, []cache.Event{{Type: cache.EventChanged, ID: 1}}},
		"stale":      {news.CompleteResult{Stale: true}, nil, nil},
		"not there":  {news.CompleteResult{VisibleID: 5, New: true}, nil, nil},
		"same news":  {news.CompleteResult{VisibleID: 1, Changed: true, RemovedID: 9}, []int64{1}, []cache.Event{{Type: cache.EventChanged, ID: 1}, {Type: cache.EventRemoved, ID: 9}}},
		"no changes": {news.CompleteResult{VisibleID: 1}, []int64{1}, nil},
	} {
		t.Run(name, func(t *testing.T) {
			w := newWorld(1)
			w.ready = true
			if tt.result.RemovedID != 0 {
				w.cards[tt.result.RemovedID] = nil
			}
			w.publisher().Completed(t.Context(), tt.result)
			w.check(t, true, tt.cards...)
			w.wantEvents(t, tt.events...)
		})
	}
}

func TestTextOfTheCard(t *testing.T) {
	w := newWorld(1, 2)
	w.articles[2] = news.Visible{ID: 2} // premium
	p := w.publisher()
	p.ClubsChanged(t.Context(), 1)
	p.ClubsChanged(t.Context(), 2)
	want := map[int64][]news.Block{1: {{Type: news.Paragraph, Text: "abola/clean/1"}}, 2: nil}
	if !reflect.DeepEqual(w.cards, want) {
		t.Errorf("cards = %v", w.cards)
	}
	w.wantEvents(t, cache.Event{Type: cache.EventChanged, ID: 1}, cache.Event{Type: cache.EventChanged, ID: 2})
}

func TestFillAtStart(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		var ids []int64
		for id := range int64(50) {
			ids = append(ids, id+1)
		}
		w := newWorld(ids...)
		w.ready = true
		w.cards[99] = nil // gone from the database while the middleware was stopped
		var running, most int
		w.onPut = func(int64) {
			w.set(func() { running++; most = max(most, running) })
			time.Sleep(time.Second)
			w.set(func() { running-- })
		}
		_, stop := w.start(t)
		w.set(func() {
			if !w.ready {
				t.Error("users must be able to read during a fill")
			}
		})
		time.Sleep(10 * time.Second)
		w.check(t, true, ids...)
		w.wantEvents(t, reset)
		if most != 8 {
			t.Errorf("%d at the same time, want 8", most)
		}
		time.Sleep(10 * time.Minute)
		stop()
		if w.fills != 1 {
			t.Errorf("%d fills without a reason", w.fills)
		}
	})
}

// An article that is new since the list was read must stay.
func TestFillKeepsNewerArticles(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		w.onPut = func(id int64) {
			if id == 1 {
				key := "k"
				w.set(func() {
					w.articles[2] = news.Visible{ID: 2, CleanTextKey: &key}
					w.cards[2] = nil
				})
			}
		}
		_, stop := w.start(t)
		w.check(t, true, 1, 2)
		stop()
	})
}

func TestFillAfterRedisLostItsData(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1, 2)
		_, stop := w.start(t)
		w.set(func() { clear(w.cards); w.ready = false })
		w.wantEvents(t, reset)
		time.Sleep(31 * time.Second)
		w.check(t, true, 1, 2)
		w.wantEvents(t, reset)
		stop()
	})
}

// Redis crashes and loads an old snapshot, which is still marked as ready.
func TestRedisRestartsWithAnOldSnapshot(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1, 2)
		w.onPut = func(int64) {
			w.set(func() {
				if w.ready {
					t.Error("the old data is still marked as ready during the fill")
				}
			})
		}
		_, stop := w.start(t)
		w.wantEvents(t, reset)
		w.set(func() {
			w.runID = "run 2"
			delete(w.cards, 2)
			w.textErr["all"] = errAway // so the first tries fail
		})
		time.Sleep(time.Minute)
		w.check(t, false, 1) // nobody may read the old data
		w.wantEvents(t)
		w.set(func() { clear(w.textErr) })
		time.Sleep(31 * time.Second)
		w.check(t, true, 1, 2)
		w.wantEvents(t, reset)
		var fills int
		w.set(func() { fills = w.fills })
		time.Sleep(5 * time.Minute)
		stop()
		if w.fills != fills {
			t.Errorf("%d fills after the good one", w.fills-fills)
		}
	})
}

// The fill remembers the run that it started with, not the one that it ended with.
func TestRedisRestartsDuringAFill(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		w.onPut = func(int64) { w.set(func() { w.runID = "run 2" }) }
		_, stop := w.start(t)
		time.Sleep(5 * time.Minute)
		stop()
		if w.fills != 2 {
			t.Errorf("%d fills, want 2", w.fills)
		}
	})
}

func TestConnectionCutNeedsNoFill(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		_, stop := w.start(t)
		w.set(func() { w.cacheErr = errAway })
		time.Sleep(5 * time.Minute)
		w.set(func() { w.cacheErr = nil })
		time.Sleep(5 * time.Minute)
		w.check(t, true, 1)
		stop()
		if w.fills != 1 {
			t.Errorf("%d fills, want 1", w.fills)
		}
	})
}

func TestRefill(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		p, stop := w.start(t)
		w.set(func() { w.articles[2] = news.Visible{ID: 2} }) // saved, but the answer was lost
		p.Refill()
		synctest.Wait()
		w.check(t, true, 1) // users still read
		time.Sleep(31 * time.Second)
		w.check(t, true, 1, 2)

		// The database is away for long, and each job asks again.
		w.set(func() { w.dbErr, w.fills = errAway, 0 })
		for range 600 {
			p.Refill()
			time.Sleep(time.Second)
		}
		w.check(t, true, 1, 2)
		w.set(func() {
			if w.fills < 19 || w.fills > 21 {
				t.Errorf("%d tries in 10 minutes, want one for each 30 seconds", w.fills)
			}
		})
		stop()
	})
}

// The database can finish a lost call just after the fill has read its list.
func TestRefillFillsTwice(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		p, stop := w.start(t)
		p.Refill()
		w.set(func() { w.dbErr = errAway }) // a failed fill does not count
		time.Sleep(31 * time.Second)
		w.set(func() { w.dbErr = nil })
		time.Sleep(30 * time.Second)
		w.set(func() { w.articles[2] = news.Visible{ID: 2} })
		w.check(t, true, 1)
		time.Sleep(30 * time.Second)
		w.check(t, true, 1, 2)
		time.Sleep(5 * time.Minute)
		stop()
		if w.fills != 4 {
			t.Errorf("%d fills, want 4: the start, a failed one and two good ones", w.fills)
		}
	})
}

// An article that moves down can leave a gap in a full feed.
func TestMovedDownCausesFill(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		p, stop := w.start(t)
		w.set(func() { w.movedDown = true })
		p.Completed(context.Background(), news.CompleteResult{VisibleID: 1, Changed: true})
		w.set(func() { w.movedDown = false })
		w.check(t, true, 1)
		time.Sleep(5 * time.Minute)
		stop()
		if w.fills != 2 {
			t.Errorf("%d fills, want 2", w.fills)
		}
	})
}

func TestRedisAway(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		p, stop := w.start(t)
		w.set(func() { w.cacheErr = errAway; w.articles[2] = news.Visible{ID: 2} })
		p.Completed(context.Background(), news.CompleteResult{VisibleID: 2, New: true})
		time.Sleep(5 * time.Minute)
		// Redis comes back with its old data, but the article storage is away now. The
		// backend must not trust the old data.
		w.set(func() { w.cacheErr = nil; w.textErr["all"] = errAway })
		time.Sleep(time.Minute)
		w.set(func() {
			if w.ready {
				t.Error("old data is still marked as ready")
			}
			clear(w.textErr)
		})
		time.Sleep(31 * time.Second)
		w.check(t, true, 1, 2)
		stop()
	})
}

func TestFailedPutClearsReady(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		p, stop := w.start(t)
		w.wantEvents(t, reset)
		w.set(func() { w.publishErr = errAway }) // Redis answers, but one command fails
		ctx, cancel := context.WithCancel(context.Background())
		cancel() // also when the caller stops
		w.set(func() { w.articles[2] = news.Visible{ID: 2} })
		p.Completed(context.Background(), news.CompleteResult{VisibleID: 2, New: true})
		w.check(t, false, 1, 2)
		w.set(func() { w.publishErr = nil })
		p.ClubsChanged(ctx, 1) // no lock from the database: only a refill
		time.Sleep(31 * time.Second)
		w.check(t, true, 1, 2)
		w.wantEvents(t, reset)
		stop()
	})
}

// When only the storage or the database is away, users can still read from Redis.
func TestOtherPartsAway(t *testing.T) {
	for name, change := range map[string]func(*world, error){
		"article storage": func(w *world, err error) { w.textErr["all"] = err },
		"database":        func(w *world, err error) { w.dbErr = err },
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(1)
				p, stop := w.start(t)
				w.wantEvents(t, reset)
				w.set(func() {
					change(w, errAway)
					key := "k"
					w.articles[2] = news.Visible{ID: 2, CleanTextKey: &key}
				})
				p.Completed(context.Background(), news.CompleteResult{VisibleID: 2, New: true})
				time.Sleep(5 * time.Minute)
				w.check(t, true, 1)
				w.wantEvents(t)
				w.set(func() { change(w, nil) })
				time.Sleep(31 * time.Second)
				w.check(t, true, 1, 2)
				w.wantEvents(t, reset)
				stop()
			})
		})
	}
}

func TestStartWhenEverythingIsAway(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		w.dbErr, w.cacheErr = errAway, errAway
		_, stop := w.start(t)
		time.Sleep(time.Minute)
		w.set(func() { w.dbErr = nil })
		time.Sleep(time.Minute)
		w.set(func() { w.cacheErr = nil })
		time.Sleep(31 * time.Second)
		w.check(t, true, 1)
		stop()
	})
}

func TestMissingText(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1, 2, 3)
		w.cards[2] = nil
		w.textErr["abola/clean/2"] = errMissing
		p, stop := w.start(t)
		w.check(t, true, 1, 3)
		w.wantEvents(t, reset)
		p.Completed(context.Background(), news.CompleteResult{VisibleID: 2, New: true})
		w.wantEvents(t) // users can't open it in Redis, so no message
		time.Sleep(5 * time.Minute)
		stop()
		if w.fills != 1 {
			t.Errorf("%d fills, one bad text must not cause more", w.fills)
		}
		if log := w.log.String(); !strings.Contains(log, "level=ERROR") || !strings.Contains(log, "id=2") {
			t.Errorf("log = %s", log)
		}
	})
}

// A write that fails during a fill must not end with a ready Redis.
func TestFailureDuringFill(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		var p *publish.Publisher
		first := true
		w.onPut = func(id int64) {
			if id != 1 || !first {
				return
			}
			first = false
			w.set(func() { w.publishErr = errAway })
			p.Completed(context.Background(), news.CompleteResult{VisibleID: 1, Changed: true})
			w.set(func() { w.publishErr = nil })
		}
		p = w.publisher()
		ctx, cancel := context.WithCancel(context.Background())
		done := make(chan error)
		go func() { done <- p.Run(ctx) }()
		synctest.Wait()
		w.check(t, false, 1)
		time.Sleep(31 * time.Second)
		w.check(t, true, 1)
		cancel()
		<-done
	})
}

// After a removal, the feeds are one article short, so a fill has to follow.
func TestRemovalCausesFill(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1)
		p, stop := w.start(t)
		p.Completed(context.Background(), news.CompleteResult{VisibleID: 1, Changed: true, RemovedID: 7})
		w.check(t, true, 1)
		time.Sleep(5 * time.Minute)
		stop()
		if w.fills != 2 {
			t.Errorf("%d fills, want 2", w.fills)
		}
	})
}

func TestStopDuringFill(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
		w.ready = true
		w.onPut = func(int64) { time.Sleep(time.Second) }
		_, stop := w.start(t)
		stop()
		if !w.ready || len(w.events) != 0 {
			t.Errorf("ready = %v, events = %v", w.ready, w.events)
		}
	})
}

// openRedis gives the real Redis, with room for 2 articles, and 1 for each club.
func openRedis(t *testing.T) (c *cache.Cache, raw *redis.Client, prefix string) {
	t.Helper()
	url := cmp.Or(os.Getenv("TEST_REDIS_URL"), "redis://127.0.0.1:56379")
	prefix = fmt.Sprintf("test-publish-%x:", rand.Uint64())
	c, err := cache.New(url, cache.Options{Prefix: prefix, FeedSize: 2, ClubSize: 1, Marshal: func(b []news.Block) (json.RawMessage, error) { return json.Marshal(b) }})
	if err != nil {
		t.Fatal(err)
	}
	opts, err := redis.ParseURL(url)
	if err != nil {
		t.Fatal(err)
	}
	raw = redis.NewClient(opts)
	t.Cleanup(func() {
		keys, _ := raw.Keys(context.Background(), prefix+"*").Result()
		raw.Del(context.Background(), append(keys, prefix+"ready")...)
		_ = raw.Close()
		_ = c.Close()
	})
	return c, raw, prefix
}

// The same work with the real Redis.
func TestWithRedis(t *testing.T) {
	c, raw, prefix := openRedis(t)
	sub := raw.Subscribe(t.Context(), prefix+"events")
	defer func() { _ = sub.Close() }()
	if _, err := sub.Receive(t.Context()); err != nil {
		t.Fatalf("Redis of compose.test.yaml is needed: %v", err)
	}

	w := newWorld(1, 2, 3, 4)
	for id, a := range w.articles {
		a.SortAt = time.UnixMilli(id * 1000)
		a.Clubs = []string{"porto"}
		w.articles[id] = a
	}
	// Redis has article 1 with an old, much newer time, and one that is gone.
	w.unlisted = []int64{1, 2}
	outdated := w.articles[1]
	outdated.SortAt = time.UnixMilli(9000)
	for _, a := range []news.Visible{outdated, {ID: 50, SortAt: time.UnixMilli(1)}} {
		if _, err := c.Put(t.Context(), a, nil); err != nil {
			t.Fatal(err)
		}
	}
	p := publish.New(w, w, c, publish.Options{IsMissing: func(error) bool { return false }}, time.Now, slog.New(slog.NewTextHandler(w, nil)))
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan error)
	go func() { done <- p.Run(ctx) }()
	msg, err := sub.ReceiveMessage(t.Context())
	if err != nil || msg.Payload != `{"type":"reset"}` {
		t.Errorf("message = %v, %v", msg, err)
	}
	cancel()
	<-done

	ids, err := c.IDs(t.Context())
	slices.Sort(ids)
	if err != nil || !slices.Equal(ids, []int64{3, 4}) {
		t.Errorf("Redis has %v, %v", ids, err)
	}
	if ready, err := c.Ready(t.Context()); err != nil || !ready {
		t.Errorf("ready = %v, %v", ready, err)
	}
}
