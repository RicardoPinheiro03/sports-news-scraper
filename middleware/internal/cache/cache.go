// Package cache writes the newest articles to Redis. The layout is in
// contracts/storage/README.md.
package cache

import (
	"bytes"
	"context"
	_ "embed" // for the scripts
	"encoding/json"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"

	"github.com/redis/go-redis/v9"
	"github.com/redis/go-redis/v9/maintnotifications"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

var (
	//go:embed put.lua
	putSource string
	//go:embed remove.lua
	removeSource string

	putScript    = redis.NewScript(putSource)
	removeScript = redis.NewScript(removeSource)
)

// Options are the settings.
type Options struct {
	Prefix   string // of all keys and of the channel. Default "news:v1:"
	FeedSize int    // default 500
	ClubSize int    // default 100
	// Marshal writes blocks in the format of clean-text.schema.json. Required.
	Marshal func([]news.Block) (json.RawMessage, error)
}

// EventType is the kind of a live message.
type EventType string

// The live messages of contracts/storage/README.md.
const (
	EventNew     EventType = "new"
	EventChanged EventType = "changed"
	EventRemoved EventType = "removed"
	EventReset   EventType = "reset" // without an id
)

// Event is one live message.
type Event struct {
	Type EventType `json:"type"`
	ID   int64     `json:"id,omitempty"`
}

// Cache is the Redis client. It is safe for use by several goroutines.
type Cache struct {
	redis *redis.Client
	opts  Options
}

// New makes a client. It connects at the first call. The only error is a bad URL.
func New(redisURL string, o Options) (*Cache, error) {
	ro, err := redis.ParseURL(redisURL)
	if err != nil {
		// Not wrapped, because the error can show the password of the URL.
		return nil, errors.New("redis: the URL is not valid")
	}
	// Redis is best effort, so a stopped one must not hold up the work for long.
	ro.DialTimeout, ro.ReadTimeout, ro.WriteTimeout = 2*time.Second, 2*time.Second, 2*time.Second
	ro.MaxRetries, ro.DialerRetries = 1, 1
	ro.ContextTimeoutEnabled = true
	// Only for the cloud product of Redis.
	ro.MaintNotificationsConfig = &maintnotifications.Config{Mode: maintnotifications.ModeDisabled}
	if o.Prefix == "" {
		o.Prefix = "news:v1:"
	}
	if o.FeedSize <= 0 {
		o.FeedSize = 500
	}
	if o.ClubSize <= 0 {
		o.ClubSize = 100
	}
	return &Cache{redis: redis.NewClient(ro), opts: o}, nil
}

// Close ends the connections.
func (c *Cache) Close() error { return c.redis.Close() }

// Ping checks the connection.
func (c *Cache) Ping(ctx context.Context) error { return c.redis.Ping(ctx).Err() }

// RunID is a random id that Redis makes at each start. So another id means that Redis was
// restarted, and perhaps loaded an old snapshot.
func (c *Cache) RunID(ctx context.Context) (string, error) {
	info, err := c.redis.Info(ctx, "server").Result()
	if err != nil {
		return "", fmt.Errorf("redis: read the run id: %w", err)
	}
	for line := range strings.Lines(info) {
		if id, ok := strings.CutPrefix(strings.TrimSpace(line), "run_id:"); ok && id != "" {
			return id, nil
		}
	}
	return "", errors.New("redis: the server gives no run id")
}

// card is the value of an article key, see redis-article.schema.json.
type card struct {
	ID          int64           `json:"id"`
	Newspaper   string          `json:"newspaper"`
	Title       string          `json:"title"`
	URL         string          `json:"url"`
	Website     string          `json:"website"`
	Section     *string         `json:"section"`
	IsPremium   *bool           `json:"is_premium"`
	PublishedAt *time.Time      `json:"published_at"`
	FirstSeenAt time.Time       `json:"first_seen_at"`
	UpdatedAt   time.Time       `json:"updated_at"`
	SortAt      time.Time       `json:"sort_at"`
	Clubs       []string        `json:"clubs"`
	Blocks      json.RawMessage `json:"blocks"`
}

func (c *Cache) marshal(a news.Visible, blocks []news.Block) ([]byte, error) {
	v := card{
		ID: a.ID, Newspaper: a.Newspaper, Title: a.Title, URL: a.URL, Website: a.Website,
		Section: a.Section, IsPremium: a.IsPremium,
		FirstSeenAt: a.FirstSeenAt.UTC(), UpdatedAt: a.UpdatedAt.UTC(), SortAt: a.SortAt.UTC(),
		Clubs: a.Clubs, Blocks: json.RawMessage("null"),
	}
	if a.PublishedAt != nil {
		t := a.PublishedAt.UTC()
		v.PublishedAt = &t
	}
	if v.Clubs == nil {
		v.Clubs = []string{}
	}
	if blocks != nil {
		var err error
		if v.Blocks, err = c.opts.Marshal(blocks); err != nil {
			return nil, err
		}
	}
	var out bytes.Buffer
	enc := json.NewEncoder(&out)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return nil, err
	}
	return bytes.TrimSpace(out.Bytes()), nil
}

// member is the name of an article in a sorted set. All have the same length, so Redis
// sorts articles with the same time by id.
func member(id int64) string { return fmt.Sprintf("%019d", id) }

// Put saves an article and its place in the feeds, in one step. Articles that are now too
// old for every feed are deleted, and this can be the article itself. Blocks is nil when the
// article has no text.
//
// movedDown is true when the article had a newer time before. Then a full feed can miss an
// article: one that was trimmed before, and is now newer than this one.
func (c *Cache) Put(ctx context.Context, a news.Visible, blocks []news.Block) (movedDown bool, err error) {
	value, err := c.marshal(a, blocks)
	if err != nil {
		return false, fmt.Errorf("redis: article %d: %w", a.ID, err)
	}
	args := []any{c.opts.Prefix, a.ID, member(a.ID), a.SortAt.UnixMilli(), value, c.opts.FeedSize, c.opts.ClubSize}
	for _, club := range a.Clubs {
		args = append(args, club)
	}
	moved, err := putScript.Run(ctx, c.redis, nil, args...).Int()
	if err != nil {
		return false, fmt.Errorf("redis: put article %d: %w", a.ID, err)
	}
	return moved == 1, nil
}

// Remove deletes an article and its place in every feed. A missing article is not an error.
func (c *Cache) Remove(ctx context.Context, id int64) error {
	pattern := escapePattern(c.opts.Prefix) + "feed:club:*"
	if err := removeScript.Run(ctx, c.redis, nil, c.opts.Prefix, id, member(id), pattern).Err(); err != nil {
		return fmt.Errorf("redis: remove article %d: %w", id, err)
	}
	return nil
}

func escapePattern(s string) string {
	return strings.NewReplacer(`\`, `\\`, `*`, `\*`, `?`, `\?`, `[`, `\[`, `]`, `\]`).Replace(s)
}

// Ready says if Redis is complete.
func (c *Cache) Ready(ctx context.Context) (bool, error) {
	n, err := c.redis.Exists(ctx, c.opts.Prefix+"ready").Result()
	return n > 0, err
}

// SetReady says that Redis is complete since at.
func (c *Cache) SetReady(ctx context.Context, at time.Time) error {
	return c.redis.Set(ctx, c.opts.Prefix+"ready", at.UTC().Format(time.RFC3339), 0).Err()
}

// ClearReady tells the backend not to use Redis.
func (c *Cache) ClearReady(ctx context.Context) error {
	return c.redis.Del(ctx, c.opts.Prefix+"ready").Err()
}

// IDs lists every article that is in a feed or has a card, in no fixed order.
func (c *Cache) IDs(ctx context.Context) ([]int64, error) {
	found := map[int64]bool{}
	add := func(s string) {
		if id, err := strconv.ParseInt(s, 10, 64); err == nil {
			found[id] = true
		}
	}
	articles, feeds := c.opts.Prefix+"article:", c.opts.Prefix+"feed"
	scan := c.redis.Scan(ctx, 0, escapePattern(articles)+"*", 1000).Iterator()
	for key := range scan.Vals(ctx) {
		add(strings.TrimPrefix(key, articles))
	}
	if err := scan.Err(); err != nil {
		return nil, err
	}
	scan = c.redis.Scan(ctx, 0, escapePattern(feeds)+"*", 1000).Iterator()
	for key := range scan.Vals(ctx) {
		members, err := c.redis.ZRange(ctx, key, 0, -1).Result()
		if err != nil {
			return nil, err
		}
		for _, m := range members {
			add(m)
		}
	}
	if err := scan.Err(); err != nil {
		return nil, err
	}
	ids := make([]int64, 0, len(found))
	for id := range found {
		ids = append(ids, id)
	}
	return ids, nil
}

// Publish sends a live message. Nobody has to listen.
func (c *Cache) Publish(ctx context.Context, e Event) error {
	body, err := json.Marshal(e)
	if err != nil {
		return err
	}
	return c.redis.Publish(ctx, c.opts.Prefix+"events", body).Err()
}
