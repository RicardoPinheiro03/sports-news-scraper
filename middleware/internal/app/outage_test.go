package app

import (
	"context"
	"fmt"
	"net/url"
	"os/exec"
	"slices"
	"strings"
	"testing"
	"time"
)

// These tests are the table "Our own parts" of ARCHITECTURE.md: stop a part, publish news,
// start it again. Then nothing is lost, nothing is saved twice, and Redis is correct.

func (w *world) news(from, to int) []message {
	clubs := []string{"benfica", "porto", "sporting"}
	var all []message
	for i := from; i < to; i++ {
		all = append(all, w.free([]string{"abola", "record"}[i%2], fmt.Sprint("n", i), clubs[i%3]))
	}
	return all
}

func TestOutage(t *testing.T) {
	for name, tt := range map[string]struct {
		stop, start func(w *world)
		// during waits until the outage has an effect.
		during func(w *world, app *instance)
	}{
		"RabbitMQ": {
			stop:   func(w *world) { w.rabbitProxy.Cut() },
			start:  func(w *world) { w.rabbitProxy.Restore() },
			during: func(_ *world, app *instance) { app.waitReady(503, "rabbitmq") },
		},
		"PostgreSQL": {
			stop:   func(w *world) { w.postgresProxy.Cut() },
			start:  func(w *world) { w.postgresProxy.Restore() },
			during: func(_ *world, app *instance) { app.waitReady(503, "postgresql") },
		},
		"article storage": {
			stop:  func(w *world) { w.storageProxy.Cut() },
			start: func(w *world) { w.storageProxy.Restore() },
			during: func(w *world, app *instance) {
				w.waitLog("message not saved yet")
				app.waitReady(200)
			},
		},
		"normalizer": {
			stop:  func(w *world) { w.normalizer.Stop() },
			start: func(w *world) { w.must(w.normalizer.Start()) },
			during: func(w *world, app *instance) {
				w.waitNumber(12, `SELECT count(*) FROM articles`) // saved, but not cleaned
				w.waitNumber(4, `SELECT count(*) FROM cleaning_jobs WHERE deferrals > 0 AND article_id > 8`)
				app.waitReady(200)
			},
		},
		"Redis": {
			stop:  func(w *world) { w.redisProxy.Cut() },
			start: func(w *world) { w.redisProxy.Restore() },
			during: func(w *world, app *instance) {
				w.waitNumber(12, `SELECT count(*) FROM articles WHERE status = 'clean'`)
				w.waitLog("Redis is not up to date")
				app.waitReady(200, "redis")
			},
		},
	} {
		t.Run(name, func(t *testing.T) {
			w, app := begin(t)
			w.publish(w.news(0, 4)...)
			w.settled(4)
			w.publish(w.news(4, 8)...)
			tt.stop(w) // some of them are still on their way
			w.publish(w.news(8, 12)...)
			tt.during(w, app)
			tt.start(w)
			w.publish(w.news(6, 14)...) // the scraper sends some of them again
			app.waitReady(200)
			w.finished(14, app)
			w.newOnce()
		})
	}
}

func TestRedisLosesItsData(t *testing.T) {
	w, app := begin(t)
	w.publish(w.news(0, 5)...)
	w.settled(5)

	w.emptyRedis(t.Context())
	w.settled(5)

	w.redisProxy.Cut()
	w.emptyRedis(t.Context())
	w.publish(w.news(5, 10)...)
	w.waitNumber(10, `SELECT count(*) FROM articles WHERE status = 'clean'`)
	w.redisProxy.Restore()
	w.finished(10, app)
	w.newOnce()
	w.mu.Lock()
	defer w.mu.Unlock()
	if !slices.Contains(w.events, "reset 0") {
		t.Errorf("no message says that Redis was filled again: %q", w.events)
	}
}

// ownRedis starts a Redis that only this test uses, so that it can crash.
func ownRedis(t *testing.T) *url.URL {
	t.Helper()
	docker := func(args ...string) string {
		out, err := exec.CommandContext(t.Context(), "docker", args...).Output()
		if err != nil {
			t.Fatalf("docker %s: %v", args[0], err)
		}
		return strings.TrimSpace(string(out))
	}
	// The same image as in compose.test.yaml. Without --save, only the test makes a snapshot.
	// DEBUG CRASH-AND-RECOVER needs the full path of the program.
	id := docker("run", "--detach", "--rm", "--publish", "127.0.0.1::6379", "redis:8-alpine",
		"/usr/local/bin/redis-server", "--save", "", "--enable-debug-command", "yes")
	t.Cleanup(func() {
		if err := exec.CommandContext(context.Background(), "docker", "rm", "--force", "--volumes", id).Run(); err != nil {
			t.Errorf("remove the Redis container: %v", err)
		}
	})
	addr := docker("port", id, "6379/tcp")
	for limit := time.Now().Add(patience); ; time.Sleep(50 * time.Millisecond) {
		out, _ := exec.CommandContext(t.Context(), "docker", "exec", id, "redis-cli", "ping").Output()
		if strings.TrimSpace(string(out)) == "PONG" {
			return &url.URL{Scheme: "redis", Host: addr}
		}
		if time.Now().After(limit) {
			t.Fatal("the own Redis does not start")
		}
	}
}

// Redis crashes and loads an old snapshot, which is still marked as ready.
func TestRedisCrashes(t *testing.T) {
	t.Parallel()
	w := newWorldWithRedis(t, ownRedis(t))
	app := w.start()
	app.waitReady(200)
	w.publish(w.news(0, 3)...)
	w.settled(3)
	w.must(w.redis.Save(t.Context()).Err())
	w.publish(w.news(3, 6)...)
	w.settled(6)

	// It ends without an answer, so an error is normal.
	_ = w.redis.Do(t.Context(), "DEBUG", "CRASH-AND-RECOVER", "0").Err()
	w.waitLog("Redis was restarted")
	w.finished(6, app)
}

func TestMiddlewareStopsInTheMiddle(t *testing.T) {
	w, first := begin(t)
	w.normalizer.SetDelay(100 * time.Millisecond)
	w.publish(w.news(0, 30)...)
	w.eventually(func() error {
		if n := w.number(`SELECT count(*) FROM articles WHERE status = 'clean'`); n < 3 {
			return fmt.Errorf("%d articles are clean", n)
		}
		return nil
	})
	first.stop()
	if n := w.number(`SELECT count(*) FROM articles WHERE status = 'clean'`); n == 30 {
		t.Error("all work was done before the stop, so this test proves nothing")
	}
	// A normal stop finishes the jobs that run, so nothing waits for the end of a lease.
	if n := w.number(`SELECT count(*) FROM cleaning_jobs WHERE next_at > now()`); n != 0 {
		t.Errorf("%d jobs were not finished", n)
	}
	w.publish(w.news(25, 35)...)

	second := w.start()
	second.waitReady(200)
	w.finished(35, second)
	w.newOnce()
}

func TestMiddlewareCrashes(t *testing.T) {
	w, first := begin(t)
	w.normalizer.SetDelay(100 * time.Millisecond)
	w.publish(w.news(0, 20)...)
	w.eventually(func() error {
		if n := w.number(`SELECT count(*) FROM articles`); n < 5 {
			return fmt.Errorf("%d articles", n)
		}
		return nil
	})
	// Without its connections, it can't finish or save anything, as after a crash.
	proxies := []interface {
		Cut()
		Restore()
	}{w.postgresProxy, w.rabbitProxy, w.redisProxy, w.storageProxy}
	for _, p := range proxies {
		p.Cut()
	}
	first.stop()
	w.publish(w.news(15, 25)...)
	for _, p := range proxies {
		p.Restore()
	}
	second := w.start()
	second.waitReady(200)
	w.finished(25, second)
	w.newOnce()
}

// The middleware saves, but stops before Redis is up to date.
func TestRedisIsRepairedAtTheNextStart(t *testing.T) {
	w, first := begin(t)
	w.publish(w.news(0, 3)...)
	w.settled(3)
	w.redisProxy.Cut()
	w.publish(w.news(3, 6)...)
	w.waitNumber(6, `SELECT count(*) FROM articles WHERE status = 'clean'`)
	first.stop()
	w.redisProxy.Restore()
	second := w.start()
	second.waitReady(200)
	w.finished(6, second)
}

func TestMiddlewareStartsBeforeTheOthers(t *testing.T) {
	t.Parallel()
	w := newWorld(t)
	w.normalizer.Stop()
	w.postgresProxy.Cut()
	w.rabbitProxy.Cut()
	w.redisProxy.Cut()
	w.storageProxy.Cut()
	app := w.start()
	app.waitReady(503, "postgresql", "rabbitmq", "redis")
	w.waitLog("the database is not ready")

	w.postgresProxy.Restore()
	app.waitReady(503, "rabbitmq", "redis")
	w.rabbitProxy.Restore()
	app.waitReady(200, "redis")
	w.publish(w.news(0, 4)...)
	w.redisProxy.Restore()
	w.storageProxy.Restore()
	w.must(w.normalizer.Start())
	app.waitReady(200)
	w.finished(4, app)
}

func TestStopBeforeTheDatabaseIsThere(t *testing.T) {
	t.Parallel()
	w := newWorld(t)
	w.postgresProxy.Cut()
	app := w.start()
	w.waitLog("the database is not ready")
	start := time.Now()
	app.stop()
	if took := time.Since(start); took > 5*time.Second {
		t.Errorf("the stop took %s", took)
	}
}

// The network forgets the connections to the database and tells nobody, but new ones work.
func TestDatabaseConnectionsFreeze(t *testing.T) {
	t.Parallel()
	w := newWorld(t)
	w.cfg.DatabaseLimit = time.Second
	app := w.start()
	app.waitReady(200)
	w.publish(w.news(0, 4)...)
	w.settled(4)
	w.postgresProxy.Freeze()
	w.publish(w.news(4, 5)...)
	w.finished(5, app)
	w.newOnce()
}
