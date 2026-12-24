// Package cleaner takes the articles that wait for cleaning, and sends them through the
// normalizer.
package cleaner

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"runtime/debug"
	"sync"
	"sync/atomic"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizer"
)

const (
	stopTime   = 15 * time.Second // for the jobs that run when Run is asked to stop
	laterDelay = 30 * time.Second // when the article is not the problem
	maxBackoff = 30 * time.Second // while the database is away
)

// retryDelays are the waits after each counted try. The last one repeats.
var retryDelays = [...]time.Duration{10 * time.Second, 30 * time.Second, time.Minute, 5 * time.Minute}

// Jobs is the list of waiting articles, in the database.
type Jobs interface {
	// ClaimJob returns nil, nil when there is nothing to do.
	ClaimJob(ctx context.Context, lease time.Duration) (*news.Job, error)
	CompleteJob(ctx context.Context, job news.Job, cleanTitle string, cleanKey *string) (news.CompleteResult, error)
	RetryJob(ctx context.Context, job news.Job, delay time.Duration, countAttempt bool, reason string) error
	FailJob(ctx context.Context, job news.Job, reason string) error
}

// Texts is the article storage.
type Texts interface {
	GetRaw(ctx context.Context, key string) (string, error)
	PutClean(ctx context.Context, website string, blocks []news.Block) (string, error)
}

// Normalizer cleans one article.
type Normalizer interface {
	Normalize(ctx context.Context, website, title string, content *string, premium *bool) (normalizer.Result, error)
}

// Publisher tells the users about a cleaned article. It is best effort.
type Publisher interface {
	Completed(ctx context.Context, r news.CompleteResult)
	// Refill asks for a repair, when it is not known what was saved. It never blocks.
	Refill()
}

// Options are the settings. A zero value means the default.
type Options struct {
	Workers     int           // 4
	MaxAttempts int           // 5
	Lease       time.Duration // 60s. After this time, another worker can take the job
	Poll        time.Duration // 5s
	// IsMissing says that a raw text is missing or broken, so a new try will not help. For
	// any other error, the article storage counts as away. Nil means never missing.
	IsMissing func(error) bool
	// IsTooLarge says that a clean text is over the size limit of the article storage, so a
	// new try will not help. Nil means never too large.
	IsTooLarge func(error) bool
}

// Cleaner runs the workers.
type Cleaner struct {
	jobs       Jobs
	texts      Texts
	normalizer Normalizer
	publisher  Publisher
	opts       Options
	log        *slog.Logger

	wake           chan struct{}
	databaseAway   atomic.Bool
	normalizerAway atomic.Bool
}

// New makes a Cleaner. Call Run to start it.
func New(jobs Jobs, texts Texts, n Normalizer, p Publisher, opts Options, log *slog.Logger) *Cleaner {
	if opts.Workers <= 0 {
		opts.Workers = 4
	}
	if opts.MaxAttempts <= 0 {
		opts.MaxAttempts = 5
	}
	if opts.Lease <= 0 {
		opts.Lease = time.Minute
	}
	if opts.Poll <= 0 {
		opts.Poll = 5 * time.Second
	}
	if opts.IsMissing == nil {
		opts.IsMissing = func(error) bool { return false }
	}
	if opts.IsTooLarge == nil {
		opts.IsTooLarge = func(error) bool { return false }
	}
	return &Cleaner{
		jobs: jobs, texts: texts, normalizer: n, publisher: p, opts: opts, log: log,
		wake: make(chan struct{}, 1),
	}
}

// Wake says that there is a new job. It never blocks.
func (c *Cleaner) Wake() {
	select {
	case c.wake <- struct{}{}:
	default: // a worker will already look
	}
}

// Run works until ctx is cancelled. Then the running jobs get 15 seconds to finish. A job
// that is not finished stays in the database, and is taken again after its lease.
func (c *Cleaner) Run(ctx context.Context) error {
	jobCtx, cancel := context.WithCancel(context.WithoutCancel(ctx))
	defer cancel()

	var workers sync.WaitGroup
	for range c.opts.Workers {
		workers.Go(func() { c.work(ctx, jobCtx) })
	}
	done := make(chan struct{})
	go func() {
		workers.Wait()
		close(done)
	}()

	<-ctx.Done()
	select {
	case <-done:
	case <-time.After(stopTime):
		cancel()
		<-done
	}
	return nil
}

// work is one worker. It takes jobs until ctx ends. A claim uses jobCtx too: when a stop cuts
// a claim that the database has already saved, that job waits for the end of its lease.
func (c *Cleaner) work(ctx, jobCtx context.Context) {
	backoff := time.Second
	for ctx.Err() == nil {
		job, err := c.jobs.ClaimJob(jobCtx, c.opts.Lease)
		switch {
		case err != nil:
			if ctx.Err() != nil {
				return
			}
			c.changed(&c.databaseAway, true, "database", err)
			wait(ctx, backoff, nil)
			backoff = min(2*backoff, maxBackoff)
		case job == nil:
			c.changed(&c.databaseAway, false, "database", nil)
			backoff = time.Second
			wait(ctx, c.opts.Poll, c.wake)
		default:
			c.changed(&c.databaseAway, false, "database", nil)
			backoff = time.Second
			c.Wake() // there may be more jobs, so another worker looks too
			c.handle(jobCtx, *job)
		}
	}
}

func wait(ctx context.Context, d time.Duration, wake <-chan struct{}) {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
	case <-timer.C:
	case <-wake:
	}
}

// changed logs that another part went away or came back, once per change.
func (c *Cleaner) changed(state *atomic.Bool, away bool, part string, err error) {
	if state.Swap(away) == away {
		return
	}
	if away {
		c.log.Error("cleaning waits, a part is away", "part", part, "error", err)
	} else {
		c.log.Info("a part is back", "part", part)
	}
}

type failureKind int

const (
	later     failureKind = iota // not the fault of the article: try again, not counted
	counted                      // try again, up to MaxAttempts
	permanent                    // never try again
)

// failure says why a job did not finish. The reason is saved in the database, so it never
// has text of the article.
type failure struct {
	kind   failureKind
	reason string
}

// handle runs one job and saves how it ended.
func (c *Cleaner) handle(ctx context.Context, job news.Job) {
	f := c.clean(ctx, job)
	if f == nil {
		return
	}
	if ctx.Err() != nil {
		c.log.Warn("job stopped, it runs again after its lease", "id", job.ArticleID)
		return
	}

	var err error
	try := job.Attempts + 1
	switch {
	case f.kind == later:
		err = c.jobs.RetryJob(ctx, job, laterDelay, false, f.reason)
	case f.kind == counted && try < c.opts.MaxAttempts:
		c.log.Warn("cleaning failed, will try again", "id", job.ArticleID, "website", job.Website, "try", try, "reason", f.reason)
		delay := retryDelays[min(max(try, 1), len(retryDelays))-1]
		err = c.jobs.RetryJob(ctx, job, delay, true, f.reason)
	default:
		c.log.Error("article can't be cleaned", "id", job.ArticleID, "website", job.Website, "try", try, "reason", f.reason)
		err = c.jobs.FailJob(ctx, job, f.reason)
	}
	if err != nil {
		// The job stays in the database, and is taken again after its lease.
		c.log.Error("the result of a job was not saved", "id", job.ArticleID, "error", err)
	}
}

// clean does the work of one job. It returns nil when the job is finished.
func (c *Cleaner) clean(ctx context.Context, job news.Job) (f *failure) {
	defer func() {
		if p := recover(); p != nil {
			// The value of a panic can have text of the article, so log only its type.
			c.log.Error("panic in a job", "id", job.ArticleID, "type", fmt.Sprintf("%T", p), "stack", string(debug.Stack()))
			f = &failure{counted, "panic"}
		}
	}()

	// After the lease, another worker can have the job, so there is no reason to go on.
	leaseCtx, cancel := context.WithTimeout(ctx, c.opts.Lease)
	defer cancel()

	var content *string
	if job.RawTextKey != nil {
		text, err := c.texts.GetRaw(leaseCtx, *job.RawTextKey)
		if err != nil && c.opts.IsMissing(err) {
			c.log.Error("the raw text can't be read", "id", job.ArticleID, "website", job.Website, "error", err)
			return &failure{permanent, "raw text is missing"}
		}
		if err != nil {
			return c.ours(ctx, job, "article storage: raw text not read", err)
		}
		content = &text
	}

	result, err := c.normalizer.Normalize(leaseCtx, job.Website, job.Title, content, job.IsPremium)
	if err != nil {
		return c.normalizerFailure(leaseCtx, err)
	}
	c.changed(&c.normalizerAway, false, "normalizer", nil)
	if result.LostCharacters {
		c.log.Warn("the raw text has lost letters", "id", job.ArticleID, "website", job.Website)
	}
	if len(result.Blocks) == 0 && job.IsPremium != nil && !*job.IsPremium {
		return &failure{permanent, "free article without text, the layout has probably changed"}
	}

	var cleanKey *string
	if len(result.Blocks) > 0 {
		key, err := c.texts.PutClean(leaseCtx, job.Website, result.Blocks)
		if err != nil && c.opts.IsTooLarge(err) {
			return &failure{permanent, "clean text is too large"}
		}
		if err != nil {
			return c.ours(ctx, job, "article storage: clean text not saved", err)
		}
		cleanKey = &key
	}
	done, err := c.jobs.CompleteJob(leaseCtx, job, result.Title, cleanKey)
	if err != nil {
		// Perhaps the database saved it and only its answer was lost. Then no later try tells
		// the users about it.
		c.publisher.Refill()
	}
	if errors.Is(err, news.ErrRejected) {
		return &failure{permanent, "database refused the article"}
	}
	if err != nil {
		return c.ours(ctx, job, "database: clean article not saved", err)
	}
	if done.Stale {
		c.log.Info("the article changed during the cleaning", "id", job.ArticleID)
		return nil
	}
	c.publisher.Completed(ctx, done)
	return nil
}

// ours is a failure of the storage or the database.
func (c *Cleaner) ours(ctx context.Context, job news.Job, reason string, err error) *failure {
	if ctx.Err() == nil {
		c.log.Error("cleaning waits", "id", job.ArticleID, "website", job.Website, "reason", reason, "error", err)
	}
	return &failure{later, reason}
}

func (c *Cleaner) normalizerFailure(leaseCtx context.Context, err error) *failure {
	switch {
	case leaseCtx.Err() != nil:
		return &failure{later, "no time left"}
	case errors.Is(err, normalizer.ErrUnavailable):
		c.changed(&c.normalizerAway, true, "normalizer", err)
		return &failure{later, "normalizer not available"}
	case errors.Is(err, normalizer.ErrPermanent):
		return &failure{permanent, err.Error()}
	default:
		return &failure{counted, err.Error()}
	}
}
