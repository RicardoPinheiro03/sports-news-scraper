// Package publish keeps Redis equal to the database, and sends the live messages.
package publish

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"sync/atomic"
	"time"

	"golang.org/x/sync/errgroup"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/cache"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// parallel is the number of articles that a fill writes at the same time.
const parallel = 8

// Database is PostgreSQL.
type Database interface {
	// WithVisible calls f with the newest state of an article, or nil when users can't see
	// it. It holds a lock on the id until f returns, so two writers can't overtake each other.
	// An error of f comes back, wrapped or not.
	WithVisible(ctx context.Context, id int64, f func(ctx context.Context, v *news.Visible) error) error
	CachedIDs(ctx context.Context, feedSize, clubSize int) ([]int64, error)
}

// Texts is the article storage.
type Texts interface {
	GetClean(ctx context.Context, key string) ([]news.Block, error)
}

// Cache is Redis.
type Cache interface {
	// Put says if the article had a newer time before, so that a feed can miss an article now.
	Put(ctx context.Context, a news.Visible, blocks []news.Block) (movedDown bool, err error)
	Remove(ctx context.Context, id int64) error
	// RunID changes at each start of Redis.
	RunID(ctx context.Context) (string, error)
	Ready(ctx context.Context) (bool, error)
	SetReady(ctx context.Context, at time.Time) error
	ClearReady(ctx context.Context) error
	IDs(ctx context.Context) ([]int64, error)
	Publish(ctx context.Context, e cache.Event) error
}

// Options are the settings. A zero value means the default.
type Options struct {
	FeedSize int           // 500
	ClubSize int           // 100
	Interval time.Duration // between two looks at Redis, 30s
	// IsMissing says that a text is missing or broken, so a new try will not help. For any
	// other error, the article storage counts as away. Required.
	IsMissing func(error) bool
}

// Publisher writes to Redis. Its errors never stop the caller, because the news is already
// safe in PostgreSQL. A later fill repairs Redis.
type Publisher struct {
	db    Database
	texts Texts
	cache Cache
	opts  Options
	now   func() time.Time
	log   *slog.Logger

	// refill asks for a new fill at the next look.
	refill atomic.Bool
	// again asks for one more fill, an interval after the next good one.
	again atomic.Bool
	// untrusted means that Redis has old data, because a write to it failed. The backend must
	// not use it until the next fill.
	untrusted atomic.Bool
	// runID is the run of Redis that the last good fill started with. Only Run uses it.
	runID string
}

// New makes a Publisher. Call Run to fill Redis and to repair it.
func New(db Database, texts Texts, c Cache, opts Options, now func() time.Time, log *slog.Logger) *Publisher {
	if opts.FeedSize <= 0 {
		opts.FeedSize = 500
	}
	if opts.ClubSize <= 0 {
		opts.ClubSize = 100
	}
	if opts.Interval <= 0 {
		opts.Interval = 30 * time.Second
	}
	return &Publisher{db: db, texts: texts, cache: c, opts: opts, now: now, log: log}
}

// cacheError is an error of Redis, not of the database or the article storage.
type cacheError struct{ err error }

func (e *cacheError) Error() string { return e.err.Error() }
func (e *cacheError) Unwrap() error { return e.err }

func inCache(err error) error {
	if err == nil {
		return nil
	}
	return &cacheError{err}
}

// Completed shows the result of a cleaning to the users.
func (p *Publisher) Completed(ctx context.Context, r news.CompleteResult) {
	if r.Stale {
		return
	}
	var events []cache.Event
	visible, err := p.sync(ctx, r.VisibleID)
	switch {
	case visible && r.New:
		events = append(events, cache.Event{Type: cache.EventNew, ID: r.VisibleID})
	case visible && r.Changed:
		events = append(events, cache.Event{Type: cache.EventChanged, ID: r.VisibleID})
	}
	if r.RemovedID != 0 {
		_, removeErr := p.sync(ctx, r.RemovedID)
		err = errors.Join(err, removeErr)
		if removeErr == nil {
			events = append(events, cache.Event{Type: cache.EventRemoved, ID: r.RemovedID})
		}
		// A full feed is now one article short. Without a fill, a much older article could
		// take the free place, and the articles between them would be missing in the list.
		p.refill.Store(true)
	}
	p.finish(ctx, r.VisibleID, err, events)
}

// Refill asks for a new fill at the next look, because Redis can be behind the database. Until
// then, users still read from Redis. The database can finish a lost call just after that fill has
// read its list, so there is a second fill one interval later. It never blocks.
func (p *Publisher) Refill() {
	p.again.Store(true)
	p.refill.Store(true)
}

// ClubsChanged shows a visible article again that changed without a cleaning, for example
// because it has a new club.
func (p *Publisher) ClubsChanged(ctx context.Context, id int64) {
	visible, err := p.sync(ctx, id)
	var events []cache.Event
	if visible {
		events = append(events, cache.Event{Type: cache.EventChanged, ID: id})
	}
	p.finish(ctx, id, err, events)
}

// finish sends the messages, and remembers a failure for the next fill.
func (p *Publisher) finish(ctx context.Context, id int64, err error, events []cache.Event) {
	for _, e := range events {
		err = errors.Join(err, inCache(p.cache.Publish(ctx, e)))
	}
	if err == nil {
		return
	}
	p.log.Warn("Redis is not up to date, it will be filled again", "id", id, "error", err)
	p.failed(ctx, err)
}

// failed remembers that Redis needs a fill. Only a failed write to Redis makes it untrusted:
// when another part is away, users can still read the recent news from Redis.
func (p *Publisher) failed(ctx context.Context, err error) {
	defer p.refill.Store(true)
	var ce *cacheError
	if !errors.As(err, &ce) {
		return
	}
	p.untrusted.Store(true)
	// Also when the caller is stopping. If Redis does not answer, the next fill tries again.
	_ = p.cache.ClearReady(context.WithoutCancel(ctx))
}

// sync writes the newest state of one article to Redis, and says if users can see it there.
func (p *Publisher) sync(ctx context.Context, id int64) (visible bool, err error) {
	err = p.db.WithVisible(ctx, id, func(ctx context.Context, v *news.Visible) error {
		if v == nil {
			return inCache(p.cache.Remove(ctx, id))
		}
		var blocks []news.Block
		if v.CleanTextKey != nil {
			var err error
			blocks, err = p.texts.GetClean(ctx, *v.CleanTextKey)
			if err != nil && p.opts.IsMissing(err) {
				p.log.Error("the clean text can't be read, the article is not in Redis", "id", id, "error", err)
				return inCache(p.cache.Remove(ctx, id))
			}
			if err != nil {
				return fmt.Errorf("clean text of article %d: %w", id, err)
			}
		}
		movedDown, err := p.cache.Put(ctx, *v, blocks)
		if err != nil {
			return inCache(err)
		}
		if movedDown {
			p.refill.Store(true)
		}
		visible = true
		return nil
	})
	return visible && err == nil, err
}

// Run fills Redis, and then looks at each interval if it needs a new fill. It returns when
// ctx is cancelled.
func (p *Publisher) Run(ctx context.Context) error {
	p.fill(ctx)
	ticker := time.NewTicker(p.opts.Interval)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-ticker.C:
			p.look(ctx)
		}
	}
}

func (p *Publisher) look(ctx context.Context) {
	needed, err := p.needsFill(ctx)
	if err != nil {
		p.log.Warn("Redis does not answer", "error", err)
		return
	}
	if needed {
		p.fill(ctx)
	}
}

func (p *Publisher) needsFill(ctx context.Context) (bool, error) {
	if p.refill.Load() {
		return true, nil
	}
	runID, err := p.cache.RunID(ctx)
	if err != nil {
		return false, err
	}
	if runID != p.runID {
		return true, nil
	}
	ready, err := p.cache.Ready(ctx)
	return !ready, err
}

// fill writes all recent articles to Redis. It deletes nothing first, so users keep reading.
func (p *Publisher) fill(ctx context.Context) {
	// Cleared before the start, so that a failure during the fill is not forgotten.
	p.refill.Store(false)
	again := p.again.Swap(false)
	start := p.now()
	n, err := p.fillAll(ctx)
	if ctx.Err() != nil {
		return // the next start fills Redis
	}
	if err != nil {
		p.log.Warn("Redis was not filled, will try again", "error", err)
		if again {
			p.again.Store(true)
		}
		p.failed(ctx, err)
		return
	}
	if again {
		p.refill.Store(true)
	}
	p.log.Info("Redis was filled", "articles", n, "took", p.now().Sub(start))
}

func (p *Publisher) fillAll(ctx context.Context) (int, error) {
	runID, err := p.cache.RunID(ctx)
	if err != nil {
		return 0, inCache(err)
	}
	if p.runID != "" && runID != p.runID {
		// After a crash, Redis can load an old snapshot that is still marked as ready.
		p.log.Warn("Redis was restarted, so its data can be old")
		p.untrusted.Store(true)
	}
	if p.untrusted.Swap(false) {
		if err := p.cache.ClearReady(ctx); err != nil {
			return 0, inCache(err)
		}
	}
	ids, err := p.db.CachedIDs(ctx, p.opts.FeedSize, p.opts.ClubSize)
	if err != nil {
		return 0, err
	}

	// What else is in Redis can be newer than the list, too old for it, or gone from the
	// database. It comes first: with an old time it could take a place in a feed that belongs
	// to an article of the list.
	wanted := make(map[int64]bool, len(ids))
	for _, id := range ids {
		wanted[id] = true
	}
	cached, err := p.cache.IDs(ctx)
	if err != nil {
		return 0, inCache(err)
	}
	var others []int64
	for _, id := range cached {
		if !wanted[id] {
			others = append(others, id)
		}
	}
	write := func(ctx context.Context, id int64) error {
		_, err := p.sync(ctx, id)
		return err
	}
	if err := each(ctx, others, write); err != nil {
		return 0, err
	}
	if err := each(ctx, ids, write); err != nil {
		return 0, err
	}

	if err := p.cache.SetReady(ctx, p.now()); err != nil {
		return 0, inCache(err)
	}
	// A write that failed during the fill cleared the ready key too early.
	if p.untrusted.Load() {
		if err := p.cache.ClearReady(ctx); err != nil {
			return 0, inCache(err)
		}
	}
	if err := p.cache.Publish(ctx, cache.Event{Type: cache.EventReset}); err != nil {
		return 0, inCache(err)
	}
	p.runID = runID
	return len(ids), nil
}

// each calls f for all ids, some at the same time, and stops at the first error.
func each(ctx context.Context, ids []int64, f func(context.Context, int64) error) error {
	g, groupCtx := errgroup.WithContext(ctx)
	g.SetLimit(parallel)
	for _, id := range ids {
		if groupCtx.Err() != nil {
			break
		}
		g.Go(func() error { return f(groupCtx, id) })
	}
	if err := g.Wait(); err != nil {
		return err
	}
	return ctx.Err()
}
