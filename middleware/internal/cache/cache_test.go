package cache_test

import (
	"cmp"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math/rand/v2"
	"os"
	"reflect"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/redis/go-redis/v9"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/cache"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

var base = time.Date(2030, 1, 2, 3, 4, 5, 678e6, time.UTC)

// marshal is a small version of the one of the article storage.
func marshal(blocks []news.Block) (json.RawMessage, error) {
	out := []map[string]any{}
	for _, b := range blocks {
		if b.Type == news.List {
			out = append(out, map[string]any{"type": b.Type, "ordered": b.Ordered, "items": b.Items})
		} else {
			out = append(out, map[string]any{"type": b.Type, "text": b.Text})
		}
	}
	return json.Marshal(out)
}

type fixture struct {
	*cache.Cache
	raw    *redis.Client
	prefix string
}

func setup(t *testing.T, feedSize, clubSize int) fixture {
	t.Helper()
	url := cmp.Or(os.Getenv("TEST_REDIS_URL"), "redis://127.0.0.1:56379")
	opts, err := redis.ParseURL(url)
	if err != nil {
		t.Fatal(err)
	}
	f := fixture{raw: redis.NewClient(opts), prefix: fmt.Sprintf("test-%x[*]:v1:", rand.Uint64())}
	f.Cache, err = cache.New(url, cache.Options{Prefix: f.prefix, FeedSize: feedSize, ClubSize: clubSize, Marshal: marshal})
	if err != nil {
		t.Fatal(err)
	}
	if err := f.Ping(t.Context()); err != nil {
		t.Fatalf("Redis of compose.test.yaml is needed: %v", err)
	}
	t.Cleanup(func() {
		if keys := f.keys(t); len(keys) > 0 {
			f.raw.Del(context.Background(), keys...)
		}
		_ = f.raw.Close()
		_ = f.Close()
	})
	return f
}

// keys lists all keys of this test, without the help of the code under test.
func (f fixture) keys(t *testing.T) []string {
	t.Helper()
	all, err := f.raw.Keys(context.Background(), "test-*").Result()
	if err != nil {
		t.Fatal(err)
	}
	return slices.DeleteFunc(all, func(k string) bool { return !strings.HasPrefix(k, f.prefix) })
}

// feed is the list of members, the newest first. The club is empty for the main feed.
func (f fixture) feed(t *testing.T, club string) []string {
	t.Helper()
	key := f.prefix + "feed"
	if club != "" {
		key += ":club:" + club
	}
	got, err := f.raw.ZRangeArgs(t.Context(), redis.ZRangeArgs{Key: key, Start: 0, Stop: -1, Rev: true}).Result()
	if err != nil {
		t.Fatal(err)
	}
	return got
}

func members(ids ...int64) []string {
	out := []string{}
	for _, id := range ids {
		out = append(out, fmt.Sprintf("%019d", id))
	}
	return out
}

func (f fixture) has(t *testing.T, id int64) bool {
	t.Helper()
	n, err := f.raw.Exists(t.Context(), fmt.Sprintf("%sarticle:%d", f.prefix, id)).Result()
	if err != nil {
		t.Fatal(err)
	}
	return n == 1
}

func article(id int64, minute int, clubs ...string) news.Visible {
	at := base.Add(time.Duration(minute) * time.Minute)
	return news.Visible{
		ID: id, Newspaper: "A Bola", Title: "Title", URL: "https://example.test/a", Website: "abola",
		FirstSeenAt: at, UpdatedAt: at, SortAt: at, Clubs: clubs,
	}
}

func put(t *testing.T, f fixture, a news.Visible) {
	t.Helper()
	if _, err := f.Put(t.Context(), a, nil); err != nil {
		t.Fatal(err)
	}
}

func same(t *testing.T, what string, got, want []string) {
	t.Helper()
	if !slices.Equal(got, want) {
		t.Errorf("%s = %v, want %v", what, got, want)
	}
}

// checkCard checks a value against contracts/storage/redis-article.schema.json.
func checkCard(t *testing.T, value string) map[string]any {
	t.Helper()
	var v map[string]any
	if err := json.Unmarshal([]byte(value), &v); err != nil {
		t.Fatal(err)
	}
	isString := func(x any) bool { _, ok := x.(string); return ok }
	isTime := func(x any) bool {
		s, ok := x.(string)
		_, err := time.Parse(time.RFC3339, s)
		return ok && err == nil && strings.HasSuffix(s, "Z")
	}
	isBool := func(x any) bool { _, ok := x.(bool); return ok }
	strings := func(x any) bool {
		list, ok := x.([]any)
		return ok && !slices.ContainsFunc(list, func(e any) bool { return !isString(e) })
	}
	orNull := func(f func(any) bool) func(any) bool { return func(x any) bool { return x == nil || f(x) } }
	blocks := func(x any) bool {
		list, ok := x.([]any)
		return ok && !slices.ContainsFunc(list, func(e any) bool {
			b, _ := e.(map[string]any)
			switch b["type"] {
			case "paragraph", "subheading", "quote":
				return !isString(b["text"])
			case "list":
				return !isBool(b["ordered"]) || !strings(b["items"])
			}
			return true
		})
	}
	fields := map[string]func(any) bool{
		"id":        func(x any) bool { n, ok := x.(float64); return ok && n == float64(int64(n)) },
		"newspaper": isString, "title": isString, "url": isString, "website": isString,
		"section": orNull(isString), "is_premium": orNull(isBool), "published_at": orNull(isTime),
		"first_seen_at": isTime, "updated_at": isTime, "sort_at": isTime,
		"clubs": strings, "blocks": orNull(blocks),
	}
	for name, ok := range fields {
		if x, there := v[name]; !there || !ok(x) {
			t.Errorf("field %s does not match the schema: %v (there: %v)", name, x, there)
		}
	}
	if len(v) != len(fields) {
		t.Errorf("%d fields, want %d", len(v), len(fields))
	}
	return v
}

func TestPutCard(t *testing.T) {
	f := setup(t, 10, 10)
	section, premium := "football", false
	published := base.In(time.FixedZone("Lisbon", 3600))
	a := article(42, 0, "benfica", "porto")
	a.Title, a.Section, a.IsPremium, a.PublishedAt = `Golo <b> & "ção"`, &section, &premium, &published
	blocks := []news.Block{{Type: news.Paragraph, Text: "a < b"}, {Type: news.List, Ordered: true, Items: []string{"x"}}}
	if _, err := f.Put(t.Context(), a, blocks); err != nil {
		t.Fatal(err)
	}
	value, err := f.raw.Get(t.Context(), f.prefix+"article:42").Result()
	if err != nil {
		t.Fatal(err)
	}
	v := checkCard(t, value)
	want := map[string]any{
		"id": 42.0, "newspaper": "A Bola", "title": a.Title, "url": a.URL, "website": "abola",
		"section": "football", "is_premium": false, "published_at": "2030-01-02T03:04:05.678Z",
		"first_seen_at": "2030-01-02T03:04:05.678Z", "updated_at": "2030-01-02T03:04:05.678Z",
		"sort_at": "2030-01-02T03:04:05.678Z", "clubs": []any{"benfica", "porto"},
		"blocks": []any{
			map[string]any{"type": "paragraph", "text": "a < b"},
			map[string]any{"type": "list", "ordered": true, "items": []any{"x"}},
		},
	}
	if !reflect.DeepEqual(v, want) {
		t.Errorf("card = %v, want %v", v, want)
	}
	for _, key := range []string{"feed", "feed:club:benfica", "feed:club:porto"} {
		got, err := f.raw.ZRangeWithScores(t.Context(), f.prefix+key, 0, -1).Result()
		if err != nil || len(got) != 1 || got[0].Member != "0000000000000000042" || got[0].Score != float64(base.UnixMilli()) {
			t.Errorf("%s = %v, %v", key, got, err)
		}
	}
}

func TestPutCardWithoutText(t *testing.T) {
	f := setup(t, 10, 10)
	put(t, f, article(1, 0))
	value, err := f.raw.Get(t.Context(), f.prefix+"article:1").Result()
	if err != nil {
		t.Fatal(err)
	}
	v := checkCard(t, value)
	if v["blocks"] != nil || v["section"] != nil || v["is_premium"] != nil || v["published_at"] != nil || len(v["clubs"].([]any)) != 0 {
		t.Errorf("card = %v", v)
	}
}

func TestFeedOrder(t *testing.T) {
	f := setup(t, 10, 10)
	put(t, f, article(9, 5, "porto"))
	put(t, f, article(10, 5, "porto")) // same time: the higher id first
	put(t, f, article(3, 7, "benfica"))
	put(t, f, article(4, 1))
	same(t, "feed", f.feed(t, ""), members(3, 10, 9, 4))
	same(t, "porto", f.feed(t, "porto"), members(10, 9))
	same(t, "benfica", f.feed(t, "benfica"), members(3))
}

func TestPutAgain(t *testing.T) {
	f := setup(t, 10, 10)
	put(t, f, article(1, 1, "benfica", "porto"))
	put(t, f, article(2, 2, "porto"))
	put(t, f, article(1, 3, "porto", "braga"))
	same(t, "feed", f.feed(t, ""), members(1, 2))
	same(t, "benfica", f.feed(t, "benfica"), members())
	same(t, "porto", f.feed(t, "porto"), members(1, 2))
	same(t, "braga", f.feed(t, "braga"), members(1))
}

func TestTrim(t *testing.T) {
	f := setup(t, 3, 2)
	put(t, f, article(1, 1, "benfica")) // stays only in the feed of the club
	for id := int64(2); id <= 5; id++ {
		put(t, f, article(id, int(id), "porto"))
	}
	same(t, "feed", f.feed(t, ""), members(5, 4, 3))
	same(t, "porto", f.feed(t, "porto"), members(5, 4))
	same(t, "benfica", f.feed(t, "benfica"), members(1))
	for id, want := range map[int64]bool{1: true, 2: false, 3: true, 4: true, 5: true} {
		if f.has(t, id) != want {
			t.Errorf("card %d: %v, want %v", id, !want, want)
		}
	}

	put(t, f, article(6, 0, "porto")) // too old for every feed
	if f.has(t, 6) {
		t.Error("an article without a feed keeps its card")
	}
	put(t, f, article(7, 7, "benfica"))
	put(t, f, article(8, 8, "benfica")) // now 1 leaves its last feed
	if f.has(t, 1) || !f.has(t, 7) {
		t.Error("the wrong card was deleted")
	}
}

func TestPutSaysMovedDown(t *testing.T) {
	f := setup(t, 1, 1)
	put(t, f, article(2, 5, "benfica"))
	for _, step := range []struct {
		name string
		a    news.Visible
		want bool
	}{
		{"not there", article(1, 9, "porto"), false},
		{"same time", article(1, 9, "porto"), false},
		{"newer", article(1, 10, "porto"), false},
		{"older", article(1, 4, "porto"), true},
		{"another article, same time", article(2, 5, "benfica"), false},
	} {
		got, err := f.Put(t.Context(), step.a, nil)
		if err != nil || got != step.want {
			t.Errorf("%s: %v, %v, want %v", step.name, got, err, step.want)
		}
	}
	put(t, f, article(3, 20)) // now 2 is only in the feed of its club
	same(t, "feed", f.feed(t, ""), members(3))
	if got, err := f.Put(t.Context(), article(2, 1, "benfica"), nil); err != nil || !got {
		t.Errorf("older in the feed of a club: %v, %v", got, err)
	}
}

func TestRunID(t *testing.T) {
	f := setup(t, 1, 1)
	first, err := f.RunID(t.Context())
	if err != nil || len(first) != 40 {
		t.Fatalf("run id = %q, %v", first, err)
	}
	// Another connection to the same run gives the same id.
	if info := f.raw.Info(t.Context(), "server").Val(); !strings.Contains(info, "run_id:"+first+"\r\n") {
		t.Errorf("%q is not the run id of the server", first)
	}
}

func TestBrokenCardIsReplaced(t *testing.T) {
	f := setup(t, 1, 1)
	for _, broken := range []string{"{", `"text"`, `{"clubs":null}`} {
		if err := f.raw.Set(t.Context(), f.prefix+"article:1", broken, 0).Err(); err != nil {
			t.Fatal(err)
		}
		put(t, f, article(1, 1, "porto"))
		if err := f.raw.Set(t.Context(), f.prefix+"article:1", broken, 0).Err(); err != nil {
			t.Fatal(err)
		}
		put(t, f, article(2, 2)) // drops article 1
		if err := f.Remove(t.Context(), 2); err != nil {
			t.Fatal(err)
		}
	}
}

func TestRemove(t *testing.T) {
	f := setup(t, 10, 10)
	put(t, f, article(1, 1, "benfica", "porto"))
	put(t, f, article(2, 2, "porto"))
	// The place in the feeds goes also when the card is lost.
	f.raw.Del(t.Context(), f.prefix+"article:1")
	for range 2 { // the second time there is nothing to do
		if err := f.Remove(t.Context(), 1); err != nil {
			t.Fatal(err)
		}
	}
	same(t, "feed", f.feed(t, ""), members(2))
	same(t, "benfica", f.feed(t, "benfica"), members())
	same(t, "porto", f.feed(t, "porto"), members(2))
	if err := f.Remove(t.Context(), 2); err != nil {
		t.Fatal(err)
	}
	if keys := f.keys(t); len(keys) != 0 {
		t.Errorf("keys left: %v", keys)
	}
}

func TestReady(t *testing.T) {
	f := setup(t, 10, 10)
	check := func(want bool) {
		t.Helper()
		if got, err := f.Ready(t.Context()); err != nil || got != want {
			t.Errorf("Ready = %v, %v, want %v", got, err, want)
		}
	}
	check(false)
	if err := f.SetReady(t.Context(), base); err != nil {
		t.Fatal(err)
	}
	check(true)
	if got := f.raw.Get(t.Context(), f.prefix+"ready").Val(); got != "2030-01-02T03:04:05Z" {
		t.Errorf("ready = %q", got)
	}
	if err := f.ClearReady(t.Context()); err != nil {
		t.Fatal(err)
	}
	check(false)
}

func TestIDs(t *testing.T) {
	f := setup(t, 10, 10)
	if ids, err := f.IDs(t.Context()); err != nil || len(ids) != 0 {
		t.Errorf("IDs of an empty Redis = %v, %v", ids, err)
	}
	put(t, f, article(1, 1, "porto"))
	f.raw.Set(t.Context(), f.prefix+"article:20", "{}", 0)
	f.raw.ZAdd(t.Context(), f.prefix+"feed", redis.Z{Member: members(300)[0]}, redis.Z{Member: "not a number"})
	f.raw.ZAdd(t.Context(), f.prefix+"feed:club:x", redis.Z{Member: members(4000)[0]})
	ids, err := f.IDs(t.Context())
	slices.Sort(ids)
	if err != nil || !slices.Equal(ids, []int64{1, 20, 300, 4000}) {
		t.Errorf("IDs = %v, %v", ids, err)
	}
}

func TestPublish(t *testing.T) {
	f := setup(t, 10, 10)
	sub := f.raw.Subscribe(t.Context(), f.prefix+"events")
	defer func() { _ = sub.Close() }()
	if _, err := sub.Receive(t.Context()); err != nil {
		t.Fatal(err)
	}
	for _, tt := range []struct {
		event cache.Event
		want  string
	}{
		{cache.Event{Type: cache.EventNew, ID: 42}, `{"type":"new","id":42}`},
		{cache.Event{Type: cache.EventChanged, ID: 42}, `{"type":"changed","id":42}`},
		{cache.Event{Type: cache.EventRemoved, ID: 42}, `{"type":"removed","id":42}`},
		{cache.Event{Type: cache.EventReset}, `{"type":"reset"}`},
	} {
		if err := f.Publish(t.Context(), tt.event); err != nil {
			t.Fatal(err)
		}
		msg, err := sub.ReceiveMessage(t.Context())
		if err != nil || msg.Payload != tt.want {
			t.Errorf("message = %v, %v, want %s", msg, err, tt.want)
		}
	}
}

// Whatever the order, the feeds have the newest articles, and each card has a feed.
func TestParallelPut(t *testing.T) {
	f := setup(t, 20, 5)
	var wg sync.WaitGroup
	for _, id := range rand.Perm(100) {
		wg.Go(func() {
			if _, err := f.Put(context.Background(), article(int64(id+1), id+1, fmt.Sprint("club", id%5)), nil); err != nil {
				t.Error(err)
			}
		})
	}
	wg.Wait()
	var want []int64
	for id := int64(100); id > 80; id-- {
		want = append(want, id)
	}
	same(t, "feed", f.feed(t, ""), members(want...))
	same(t, "club0", f.feed(t, "club0"), members(96, 91, 86, 81, 76))
	ids, err := f.IDs(t.Context())
	if err != nil || len(ids) != 25 { // 20 in the feed, and one more for each club
		t.Errorf("%d articles, %v", len(ids), err)
	}
	for _, id := range ids {
		if !f.has(t, id) {
			t.Errorf("article %d has a place but no card", id)
		}
	}
}

func TestMarshalError(t *testing.T) {
	bad := errors.New("bad block")
	c, err := cache.New("redis://127.0.0.1:1", cache.Options{Marshal: func([]news.Block) (json.RawMessage, error) { return nil, bad }})
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = c.Close() }()
	if _, err := c.Put(t.Context(), article(1, 1), []news.Block{{}}); !errors.Is(err, bad) {
		t.Errorf("got %v", err)
	}
}

func TestRedisAway(t *testing.T) {
	c, err := cache.New("redis://127.0.0.1:1", cache.Options{Marshal: marshal})
	if err != nil {
		t.Fatalf("a stopped Redis is not an error of New: %v", err)
	}
	defer func() { _ = c.Close() }()
	ctx := t.Context()
	_, readyErr := c.Ready(ctx)
	_, idsErr := c.IDs(ctx)
	_, putErr := c.Put(ctx, article(1, 1), nil)
	_, runErr := c.RunID(ctx)
	for name, err := range map[string]error{
		"Put": putErr, "RunID": runErr, "Remove": c.Remove(ctx, 1), "Ready": readyErr, "IDs": idsErr,
		"SetReady": c.SetReady(ctx, base), "ClearReady": c.ClearReady(ctx),
		"Publish": c.Publish(ctx, cache.Event{Type: cache.EventReset}), "Ping": c.Ping(ctx),
	} {
		if err == nil {
			t.Errorf("%s: no error", name)
		}
	}
}

func TestBadURL(t *testing.T) {
	for _, url := range []string{"", "http://x", "redis://:hunter2@host:port\x7f/0"} {
		_, err := cache.New(url, cache.Options{})
		if err == nil {
			t.Errorf("%q: no error", url)
		} else if strings.Contains(err.Error(), "hunter2") {
			t.Errorf("the error shows the password: %v", err)
		}
	}
}
