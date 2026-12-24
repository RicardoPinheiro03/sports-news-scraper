package store

import (
	"context"
	"errors"
	"fmt"
	"sync"
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

func TestWithVisibleGivesBackTheError(t *testing.T) {
	s := newStore(t)
	want := errors.New("redis is away")
	err := s.WithVisible(t.Context(), 1, func(_ context.Context, v *news.Visible) error {
		if v != nil {
			t.Errorf("got %v for an unknown article", v)
		}
		return want
	})
	if err != want { //nolint:errorlint // it must be the same error
		t.Errorf("got %v, want %v", err, want)
	}
	// The lock is free again.
	visible(t, s, 1)
}

func TestWithVisibleLimitsTheFunction(t *testing.T) {
	s := newStore(t)
	idle, err := time.ParseDuration(serverSettings["idle_in_transaction_session_timeout"])
	must(t, err)
	must(t, s.WithVisible(t.Context(), 1, func(ctx context.Context, _ *news.Visible) error {
		end, ok := ctx.Deadline()
		if left := time.Until(end); !ok || left < 40*time.Second || left > idle-10*time.Second {
			t.Errorf("the function has %v (limit: %v), PostgreSQL waits %v", left, ok, idle)
		}
		return nil
	}))

	s.visibleLimit = 20 * time.Millisecond
	err = s.WithVisible(t.Context(), 1, func(ctx context.Context, _ *news.Visible) error {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(20 * time.Second):
			return errors.New("the limit did not work")
		}
	})
	if !errors.Is(err, context.DeadlineExceeded) {
		t.Errorf("got %v, want the end of the limit", err)
	}
	visible(t, s, 1) // the lock is free again
}

func TestWithVisibleRunsOneAtATimeWithFreshData(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	id := saveClean(t, s, a, "Clean").VisibleID
	other := saveClean(t, s, article("abola", "2"), "Other").VisibleID

	var mu sync.Mutex
	var order []string
	saw := func(v *news.Visible) {
		mu.Lock()
		defer mu.Unlock()
		order = append(order, v.Title)
	}
	second := make(chan error, 1)
	must(t, s.WithVisible(t.Context(), id, func(_ context.Context, v *news.Visible) error {
		go func() {
			second <- s.WithVisible(t.Context(), id, func(_ context.Context, v *news.Visible) error {
				saw(v)
				return nil
			})
		}()
		waitForBlocked(t, s, 1)
		if visible(t, s, other) == nil { // another article is not blocked
			t.Error("the other article is not visible")
		}
		// The second one already waits, and must still see this change.
		exec(t, s, `UPDATE articles SET title = 'Newer' WHERE id = $1`, id)
		saw(v)
		return nil
	}))
	must(t, <-second)
	equalList(t, "order", order, []string{"Clean", "Newer"})
}

func TestCachedIDs(t *testing.T) {
	s := newStore(t)
	add := func(n int, club string) int64 {
		a := article("abola", fmt.Sprint(n))
		a.Tags = []string{club}
		a.PublishedAt, a.SeenAt = nil, base.Add(time.Duration(n)*time.Hour)
		return saveClean(t, s, a, fmt.Sprintf("Clean %d", n)).VisibleID
	}
	cached := func(feed, club int) []int64 {
		t.Helper()
		ids, err := s.CachedIDs(t.Context(), feed, club)
		must(t, err)
		return ids
	}
	equalList(t, "empty", cached(5, 5), nil)
	add(1, "porto")
	porto := add(2, "porto")
	b3, b4, b5 := add(3, "benfica"), add(4, "benfica"), add(5, "benfica")
	hidden := article("abola", "hidden")
	hidden.SeenAt = base.Add(99 * time.Hour)
	save(t, s, hidden)

	equalList(t, "feed and clubs", cached(3, 1), []int64{b5, b4, b3, porto})
	equalList(t, "only clubs", cached(0, 1), []int64{b5, porto})
	equalList(t, "only feed", cached(2, 0), []int64{b5, b4})
	equal(t, "all", len(cached(100, 100)), 5)
}
