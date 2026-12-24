package app

import (
	"bytes"
	"context"
	"errors"
	"log/slog"
	"slices"
	"strings"
	"testing"
	"testing/synctest"
	"time"
)

var quiet = slog.New(slog.DiscardHandler)

func TestPartsStopInOrder(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		parent, cancel := context.WithCancel(t.Context())
		sup, ctx := newSupervisor(parent, quiet)
		var stopped []string
		slow := func(name string) func(context.Context) error {
			return func(ctx context.Context) error {
				<-ctx.Done()
				time.Sleep(time.Second)
				stopped = append(stopped, name)
				return nil
			}
		}
		a, b := sup.start("a", slow("a")), sup.start("b", slow("b"))
		cancel()
		<-ctx.Done()
		sup.stop(a, b)
		if !slices.Equal(stopped, []string{"a", "b"}) || sup.err() != nil {
			t.Errorf("stopped %v, error %v", stopped, sup.err())
		}
	})
}

func TestSlowPartDoesNotHoldUpTheNext(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		start := time.Now()
		sup, _ := newSupervisor(t.Context(), quiet)
		var second time.Duration
		a := sup.start("a", func(ctx context.Context) error {
			<-ctx.Done()
			time.Sleep(22 * time.Second)
			return nil
		})
		b := sup.start("b", func(ctx context.Context) error {
			<-ctx.Done()
			second = time.Since(start)
			return nil
		})
		sup.stop(a, b)
		if second != turnLimit || time.Since(start) != 22*time.Second {
			t.Errorf("b was asked after %s, all took %s", second, time.Since(start))
		}
	})
}

func TestStopHasALimit(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		start := time.Now()
		sup, _ := newSupervisor(t.Context(), quiet)
		var parts []*part
		for range 4 {
			parts = append(parts, sup.start("stuck", func(context.Context) error {
				time.Sleep(time.Hour)
				return nil
			}))
		}
		sup.stop(parts...)
		if took := time.Since(start); took != stopLimit {
			t.Errorf("took %s", took)
		}
		time.Sleep(time.Hour) // synctest wants all goroutines to end
	})
}

func TestOneFailedPartStopsAll(t *testing.T) {
	broken := errors.New("broken")
	for name, tt := range map[string]struct {
		run  func(context.Context) error
		want string
	}{
		"error":     {func(context.Context) error { return broken }, "b: broken"},
		"early end": {func(context.Context) error { return nil }, "b: stopped by itself"},
		"panic":     {func(context.Context) error { panic("secret title") }, "b: panic (string)"},
	} {
		t.Run(name, func(t *testing.T) {
			synctest.Test(t, func(t *testing.T) {
				var logs bytes.Buffer
				sup, ctx := newSupervisor(t.Context(), slog.New(slog.NewTextHandler(&logs, nil)))
				a := sup.start("a", func(ctx context.Context) error {
					<-ctx.Done()
					return nil
				})
				b := sup.start("b", tt.run)
				<-ctx.Done()
				sup.stop(a, b)
				if err := sup.err(); err == nil || err.Error() != tt.want {
					t.Errorf("got %v, want %s", err, tt.want)
				}
				if name == "error" && !errors.Is(sup.err(), broken) {
					t.Error("the cause is lost")
				}
				if strings.Contains(logs.String(), "secret") {
					t.Error("the value of the panic is in the log")
				}
			})
		})
	}
}

func TestMigrateTriesUntilItWorks(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		start, tries := time.Now(), 0
		ok := migrate(t.Context(), func(context.Context) error {
			if tries++; tries < 8 {
				return errors.New("away")
			}
			return nil
		}, quiet)
		// 1 + 2 + 4 + 8 + 16 + 30 + 30
		if took := time.Since(start); !ok || took != 91*time.Second {
			t.Errorf("got %v after %s", ok, took)
		}
	})
}

func TestMigrateEndsWithItsContext(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
		defer cancel()
		if migrate(ctx, func(context.Context) error { return errors.New("away") }, quiet) {
			t.Error("got true")
		}
	})
}
