package cleaner_test

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"log/slog"
	"reflect"
	"strings"
	"sync"
	"testing"
	"testing/synctest"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/cleaner"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizer"
)

const secretTitle = "SECRET title"

type row struct {
	job    news.Job
	next   time.Time
	done   bool
	reason string // of FailJob
	title  string
	key    *string
}

type retry struct {
	delay  time.Duration
	count  bool
	reason string
}

// world has the fakes of all the parts around the cleaner. Tests run it inside synctest,
// so the clock is not real.
type world struct {
	mu        sync.Mutex
	rows      []*row
	claims    int
	retries   []retry
	completed []news.CompleteResult
	refills   int

	claimErr, getErr, putErr, completeErr, saveErr error
	stale                                          bool
	claimDelay                                     time.Duration
	normalize                                      func(ctx context.Context, content *string) (normalizer.Result, error)
	log                                            bytes.Buffer
}

func newWorld(jobs ...news.Job) *world {
	w := &world{}
	for _, j := range jobs {
		w.rows = append(w.rows, &row{job: j})
	}
	w.normalize = func(context.Context, *string) (normalizer.Result, error) {
		return normalizer.Result{Title: "clean", Blocks: []news.Block{{Type: news.Paragraph, Text: "x"}}}, nil
	}
	return w
}

func (w *world) Write(p []byte) (int, error) { // the log
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.log.Write(p)
}

func (w *world) set(f func()) {
	w.mu.Lock()
	defer w.mu.Unlock()
	f()
}

func (w *world) ClaimJob(ctx context.Context, lease time.Duration) (*news.Job, error) {
	job, err := w.claim(lease)
	if w.claimDelay > 0 { // the database has saved it, but the answer is still on its way
		select {
		case <-ctx.Done():
		case <-time.After(w.claimDelay):
		}
	}
	if ctx.Err() != nil {
		return nil, ctx.Err()
	}
	return job, err
}

func (w *world) claim(lease time.Duration) (*news.Job, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.claims++
	if w.claimErr != nil {
		return nil, w.claimErr
	}
	for _, r := range w.rows {
		if !r.done && !r.next.After(time.Now()) {
			r.next = time.Now().Add(lease)
			job := r.job
			return &job, nil
		}
	}
	return nil, nil
}

func (w *world) find(job news.Job) *row {
	for _, r := range w.rows {
		if r.job.ArticleID == job.ArticleID {
			return r
		}
	}
	return nil
}

func (w *world) CompleteJob(ctx context.Context, job news.Job, title string, key *string) (news.CompleteResult, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	if err := errors.Join(ctx.Err(), w.completeErr); err != nil {
		return news.CompleteResult{}, err
	}
	r := w.find(job)
	r.done, r.title, r.key = true, title, key
	return news.CompleteResult{Stale: w.stale, VisibleID: job.ArticleID, New: true}, nil
}

func (w *world) RetryJob(ctx context.Context, job news.Job, delay time.Duration, count bool, reason string) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if err := errors.Join(ctx.Err(), w.saveErr); err != nil {
		return err
	}
	r := w.find(job)
	r.next = time.Now().Add(delay)
	if count {
		r.job.Attempts++
	}
	w.retries = append(w.retries, retry{delay, count, reason})
	return nil
}

func (w *world) FailJob(ctx context.Context, job news.Job, reason string) error {
	w.mu.Lock()
	defer w.mu.Unlock()
	if err := errors.Join(ctx.Err(), w.saveErr); err != nil {
		return err
	}
	r := w.find(job)
	r.done, r.reason = true, reason
	return nil
}

func (w *world) GetRaw(_ context.Context, key string) (string, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return "raw of " + key, w.getErr
}

func (w *world) PutClean(_ context.Context, website string, _ []news.Block) (string, error) {
	w.mu.Lock()
	defer w.mu.Unlock()
	return website + "/clean/1", w.putErr
}

func (w *world) Normalize(ctx context.Context, _, _ string, content *string, _ *bool) (normalizer.Result, error) {
	w.mu.Lock()
	f := w.normalize
	w.mu.Unlock()
	return f(ctx, content)
}

func (w *world) Completed(_ context.Context, r news.CompleteResult) {
	w.mu.Lock()
	defer w.mu.Unlock()
	w.completed = append(w.completed, r)
}

func (w *world) Refill() { w.set(func() { w.refills++ }) }

func (w *world) start(opts cleaner.Options) (c *cleaner.Cleaner, stop func()) {
	ctx, cancel := context.WithCancel(context.Background())
	c = cleaner.New(w, w, w, w, opts, slog.New(slog.NewTextHandler(w, nil)))
	done := make(chan error)
	go func() { done <- c.Run(ctx) }()
	return c, func() {
		cancel()
		<-done
	}
}

// run lets the cleaner work for a time of the fake clock.
func (w *world) run(t *testing.T, d time.Duration) {
	t.Helper()
	_, stop := w.start(cleaner.Options{})
	time.Sleep(d)
	stop()
	if strings.Contains(w.log.String(), "SECRET") {
		t.Errorf("the log has text of the article: %s", w.log.String())
	}
}

func freeJob(id int64) news.Job {
	key, premium := "abola/raw/1", false
	return news.Job{ArticleID: id, Token: 1, Website: "abola", Title: secretTitle, RawTextKey: &key, IsPremium: &premium}
}

func TestCleanFreeArticle(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(1))
		var got *string
		ok := w.normalize
		w.normalize = func(ctx context.Context, content *string) (normalizer.Result, error) {
			got = content
			return ok(ctx, content)
		}
		w.run(t, time.Second)
		r := w.rows[0]
		if got == nil || *got != "raw of abola/raw/1" {
			t.Errorf("content = %v", got)
		}
		if !r.done || r.title != "clean" || r.key == nil || *r.key != "abola/clean/1" {
			t.Errorf("row = %+v", r)
		}
		if want := []news.CompleteResult{{VisibleID: 1, New: true}}; !reflect.DeepEqual(w.completed, want) {
			t.Errorf("completed = %+v", w.completed)
		}
	})
}

func TestCleanPremiumArticle(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		premium := true
		w := newWorld(news.Job{ArticleID: 1, Title: secretTitle, IsPremium: &premium}, news.Job{ArticleID: 2, Title: secretTitle})
		w.getErr, w.putErr = errors.New("not used"), errors.New("not used")
		w.normalize = func(_ context.Context, content *string) (normalizer.Result, error) {
			if content != nil {
				t.Error("there is no text")
			}
			return normalizer.Result{Title: "clean"}, nil
		}
		w.run(t, time.Second)
		for _, r := range w.rows {
			if !r.done || r.title != "clean" || r.key != nil {
				t.Errorf("row = %+v", r)
			}
		}
	})
}

func TestStaleIsNotPublished(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(1))
		w.stale = true
		w.run(t, time.Second)
		if len(w.completed) != 0 || len(w.retries) != 0 {
			t.Errorf("completed = %v, retries = %v", w.completed, w.retries)
		}
	})
}

func TestLostCharactersAreLogged(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(77))
		w.normalize = func(context.Context, *string) (normalizer.Result, error) {
			return normalizer.Result{Title: "SECRET", LostCharacters: true, Blocks: []news.Block{{Type: news.Paragraph, Text: "SECRET"}}}, nil
		}
		w.run(t, time.Second)
		if log := w.log.String(); !strings.Contains(log, "level=WARN") || !strings.Contains(log, "id=77") {
			t.Errorf("log = %s", log)
		}
	})
}

func TestPermanentFailures(t *testing.T) {
	refused := func(context.Context, *string) (normalizer.Result, error) {
		return normalizer.Result{}, normalizer.ErrPermanent
	}
	noBlocks := func(context.Context, *string) (normalizer.Result, error) {
		return normalizer.Result{Title: "clean"}, nil
	}
	for name, change := range map[string]func(*world){
		"normalizer refuses":  func(w *world) { w.normalize = refused },
		"free without blocks": func(w *world) { w.normalize = noBlocks },
		"database refuses":    func(w *world) { w.completeErr = news.ErrRejected },
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(freeJob(1))
				change(w)
				w.run(t, time.Second)
				if r := w.rows[0]; !r.done || r.reason == "" || len(w.retries) != 0 || len(w.completed) != 0 {
					t.Errorf("row = %+v, retries = %v", r, w.retries)
				}
				if log := w.log.String(); !strings.Contains(log, "level=ERROR") || !strings.Contains(log, "id=1 website=abola") {
					t.Errorf("log = %s", log)
				}
			})
		})
	}
}

func TestMissingRawText(t *testing.T) {
	errMissing := errors.New("missing")
	isMissing := func(err error) bool { return errors.Is(err, errMissing) }
	for name, tt := range map[string]struct {
		err       error
		isMissing func(error) bool
		failed    bool
	}{
		"missing":      {fmt.Errorf("read: %w", errMissing), isMissing, true},
		"storage away": {errors.New("away"), isMissing, false},
		"no IsMissing": {errMissing, nil, false},
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(freeJob(1))
				w.getErr = tt.err
				_, stop := w.start(cleaner.Options{IsMissing: tt.isMissing})
				time.Sleep(time.Second)
				stop()
				r := w.rows[0]
				if tt.failed && (!r.done || r.reason != "raw text is missing" || len(w.retries) != 0) {
					t.Errorf("row = %+v, retries = %v", r, w.retries)
				}
				if !tt.failed && (r.done || len(w.retries) != 1 || w.retries[0].count) {
					t.Errorf("row = %+v, retries = %v", r, w.retries)
				}
				if len(w.completed) != 0 {
					t.Errorf("completed = %v", w.completed)
				}
			})
		})
	}
}

func TestTooLargeCleanText(t *testing.T) {
	errTooLarge := errors.New("too large")
	for name, tt := range map[string]struct {
		isTooLarge func(error) bool
		failed     bool
	}{
		"too large":     {func(err error) bool { return errors.Is(err, errTooLarge) }, true},
		"no IsTooLarge": {nil, false},
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(freeJob(1))
				w.putErr = fmt.Errorf("save: %w", errTooLarge)
				_, stop := w.start(cleaner.Options{IsTooLarge: tt.isTooLarge})
				time.Sleep(time.Second)
				stop()
				r := w.rows[0]
				if tt.failed && (!r.done || r.reason != "clean text is too large" || len(w.retries) != 0) {
					t.Errorf("row = %+v, retries = %v", r, w.retries)
				}
				if !tt.failed && (r.done || len(w.retries) != 1 || w.retries[0].count) {
					t.Errorf("row = %+v, retries = %v", r, w.retries)
				}
			})
		})
	}
}

// The database can have saved the article although it gave an error, so Redis needs a repair.
func TestUnknownResultAsksForRefill(t *testing.T) {
	for name, tt := range map[string]struct {
		err  error
		want int
	}{
		"saved":       {nil, 0},
		"answer lost": {errors.New("connection cut"), 1},
		"refused":     {news.ErrRejected, 1},
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(freeJob(1))
				w.completeErr = tt.err
				w.run(t, time.Second)
				if w.refills != tt.want {
					t.Errorf("%d refills, want %d", w.refills, tt.want)
				}
			})
		})
	}
}

func TestCountedFailures(t *testing.T) {
	for name, normalize := range map[string]func(context.Context, *string) (normalizer.Result, error){
		"error": func(context.Context, *string) (normalizer.Result, error) {
			return normalizer.Result{}, errors.New("normalizer: Internal")
		},
		"panic": func(context.Context, *string) (normalizer.Result, error) { panic("SECRET text") },
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(freeJob(1))
				w.normalize = normalize
				w.run(t, time.Hour)
				var delays []time.Duration
				for _, r := range w.retries {
					if !r.count {
						t.Error("the try was not counted")
					}
					delays = append(delays, r.delay)
				}
				want := []time.Duration{10 * time.Second, 30 * time.Second, time.Minute, 5 * time.Minute}
				if !reflect.DeepEqual(delays, want) {
					t.Errorf("delays = %v, want %v", delays, want)
				}
				if r := w.rows[0]; !r.done || r.reason == "" || strings.Contains(r.reason, "SECRET") {
					t.Errorf("not failed after 5 tries: %+v", r)
				}
			})
		})
	}
}

func TestPanicDoesNotStopTheWorker(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(1), freeJob(2))
		ok, calls := w.normalize, 0
		w.normalize = func(ctx context.Context, content *string) (normalizer.Result, error) {
			if calls++; calls == 1 {
				panic("x")
			}
			return ok(ctx, content)
		}
		_, stop := w.start(cleaner.Options{Workers: 1})
		time.Sleep(time.Minute)
		stop()
		if !w.rows[0].done || !w.rows[1].done || w.rows[0].job.Attempts != 1 {
			t.Errorf("rows = %+v, %+v", w.rows[0], w.rows[1])
		}
	})
}

// Each of these parts is away for a long time. The article must survive it.
func TestAwayIsNotCounted(t *testing.T) {
	for name, change := range map[string]func(*world, error){
		"normalizer": func(w *world, err error) {
			if err != nil {
				w.normalize = func(context.Context, *string) (normalizer.Result, error) {
					return normalizer.Result{}, normalizer.ErrUnavailable
				}
			} else {
				w.normalize = newWorld().normalize
			}
		},
		"storage read":  func(w *world, err error) { w.getErr = err },
		"storage write": func(w *world, err error) { w.putErr = err },
		"database":      func(w *world, err error) { w.completeErr = err },
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(freeJob(1))
				change(w, errors.New("away"))
				_, stop := w.start(cleaner.Options{})
				time.Sleep(time.Hour)
				w.set(func() {
					if w.rows[0].done || w.rows[0].job.Attempts != 0 || len(w.retries) < 50 {
						t.Errorf("row = %+v, %d retries", w.rows[0], len(w.retries))
					}
					for _, r := range w.retries {
						if r.delay != 30*time.Second || r.count {
							t.Errorf("retry = %+v", r)
						}
					}
					change(w, nil)
				})
				time.Sleep(time.Minute)
				stop()
				if !w.rows[0].done || w.rows[0].title != "clean" {
					t.Error("not cleaned after the part came back")
				}
				if n := strings.Count(w.log.String(), "part=normalizer"); name == "normalizer" && n != 2 {
					t.Errorf("%d log lines, want one per change: %s", n, w.log.String())
				}
			})
		})
	}
}

func TestDatabaseAway(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(1))
		w.claimErr = errors.New("away")
		c, stop := w.start(cleaner.Options{Workers: 1})
		time.Sleep(10 * time.Minute)
		w.set(func() {
			// 1, 2, 4, 8, 16 and then each 30 seconds.
			if w.claims < 20 || w.claims > 26 {
				t.Errorf("claims = %d", w.claims)
			}
			w.claimErr = nil
		})
		c.Wake()
		time.Sleep(31 * time.Second)
		stop()
		if !w.rows[0].done {
			t.Error("not cleaned after the database came back")
		}
		if n := strings.Count(w.log.String(), "part=database"); n != 2 {
			t.Errorf("%d log lines, want one per change: %s", n, w.log.String())
		}
	})
}

func TestResultNotSaved(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(1))
		w.completeErr, w.saveErr = errors.New("away"), errors.New("away")
		_, stop := w.start(cleaner.Options{})
		time.Sleep(10 * time.Second)
		w.set(func() { w.completeErr, w.saveErr = nil, nil })
		time.Sleep(45 * time.Second)
		w.set(func() {
			if w.rows[0].done {
				t.Error("taken before the end of the lease")
			}
		})
		time.Sleep(25 * time.Second)
		stop()
		if !w.rows[0].done {
			t.Error("not taken again after the lease")
		}
	})
}

func TestSlowJobGivesUpAtTheLease(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(1))
		w.normalize = func(ctx context.Context, _ *string) (normalizer.Result, error) {
			<-ctx.Done()
			return normalizer.Result{}, ctx.Err()
		}
		w.run(t, 61*time.Second)
		if len(w.retries) != 1 || w.retries[0].count {
			t.Errorf("retries = %+v", w.retries)
		}
	})
}

func TestWakeAndPoll(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld()
		c, stop := w.start(cleaner.Options{})
		time.Sleep(time.Second)
		w.set(func() { w.rows = append(w.rows, &row{job: freeJob(1)}) })
		for range 100 {
			c.Wake() // must not block
		}
		synctest.Wait()
		w.set(func() {
			if !w.rows[0].done {
				t.Error("Wake did not start the job")
			}
			w.rows = append(w.rows, &row{job: freeJob(2)})
		})
		time.Sleep(5 * time.Second)
		synctest.Wait()
		stop()
		if !w.rows[1].done {
			t.Error("the job was not found without Wake")
		}
	})
}

func TestOneWakeStartsAllWorkers(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld()
		ok := w.normalize
		w.normalize = func(ctx context.Context, content *string) (normalizer.Result, error) {
			time.Sleep(time.Second)
			return ok(ctx, content)
		}
		c, stop := w.start(cleaner.Options{Workers: 4, Poll: time.Hour})
		synctest.Wait()
		w.set(func() {
			for id := range int64(8) {
				w.rows = append(w.rows, &row{job: freeJob(id + 1)})
			}
		})
		c.Wake()
		time.Sleep(2500 * time.Millisecond) // 8 jobs of 1 second with 4 workers
		w.set(func() {
			if len(w.completed) != 8 {
				t.Errorf("%d jobs done, want 8", len(w.completed))
			}
		})
		stop()
	})
}

func TestStop(t *testing.T) {
	for name, tt := range map[string]struct {
		work, want time.Duration
		done       bool
	}{
		"a job finishes":    {10 * time.Second, 9 * time.Second, true},
		"a job is too long": {40 * time.Second, 15 * time.Second, false},
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				w := newWorld(freeJob(1), freeJob(2))
				ok := w.normalize
				w.normalize = func(ctx context.Context, content *string) (normalizer.Result, error) {
					select {
					case <-time.After(tt.work):
						return ok(ctx, content)
					case <-ctx.Done():
						return normalizer.Result{}, ctx.Err()
					}
				}
				_, stop := w.start(cleaner.Options{Workers: 1})
				time.Sleep(time.Second)
				start := time.Now()
				stop()
				if got := time.Since(start); got != tt.want {
					t.Errorf("stopped after %v, want %v", got, tt.want)
				}
				if w.rows[0].done != tt.done || len(w.retries) != 0 {
					t.Errorf("row = %+v, retries = %v", w.rows[0], w.retries)
				}
				if w.rows[1].done || !w.rows[1].next.IsZero() {
					t.Error("a new job was taken after the stop")
				}
			})
		})
	}
}

func TestStopDuringAClaim(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld(freeJob(1))
		w.claimDelay = time.Second
		_, stop := w.start(cleaner.Options{Workers: 1})
		time.Sleep(500 * time.Millisecond)
		stop()
		if !w.rows[0].done {
			t.Error("the claimed job waits for the end of its lease")
		}
	})
}

func TestStopDuringAClaimHasALimit(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		w := newWorld()
		w.claimDelay = time.Hour
		_, stop := w.start(cleaner.Options{})
		time.Sleep(time.Second)
		start := time.Now()
		stop()
		if took := time.Since(start); took != 15*time.Second {
			t.Errorf("the stop took %s", took)
		}
	})
}
