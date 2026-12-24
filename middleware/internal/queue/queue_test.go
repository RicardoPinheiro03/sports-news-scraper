package queue

import (
	"bytes"
	"cmp"
	"context"
	"crypto/rand"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/url"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/testnet"
)

const patience = 20 * time.Second // how long a test waits for something that must happen

func brokerURL() string {
	return cmp.Or(os.Getenv("TEST_RABBITMQ_URL"), "amqp://guest:guest@127.0.0.1:55672/")
}

// logs collects the log, because some tests check it.
type logs struct {
	mu  sync.Mutex
	buf bytes.Buffer
}

func (l *logs) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.buf.Write(p)
}

func (l *logs) String() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.buf.String()
}

// broker is the test's own connection, with names that no other test uses.
type broker struct {
	t        *testing.T
	conn     *amqp.Connection
	topology Topology
	logs     *logs
}

func newBroker(t *testing.T) *broker {
	t.Helper()
	conn, err := amqp.Dial(brokerURL())
	if err != nil {
		t.Fatalf("RabbitMQ of compose.test.yaml is needed: %v", err)
	}
	prefix := "test-" + strings.ToLower(rand.Text()) + "-"
	b := &broker{t: t, conn: conn, logs: &logs{}, topology: Topology{
		Exchange: prefix + "news", Raw: prefix + "raw", Checks: prefix + "checks", Failed: prefix + "failed",
	}}
	t.Cleanup(func() {
		b.do(func(ch *amqp.Channel) error {
			for _, name := range []string{b.topology.Raw, b.topology.Checks, b.topology.Failed} {
				if _, err := ch.QueueDelete(name, false, false, false); err != nil {
					return err
				}
			}
			return ch.ExchangeDelete(b.topology.Exchange, false, false)
		})
		_ = conn.Close()
		if t.Failed() {
			t.Logf("the log:\n%s", b.logs)
		}
	})
	return b
}

// do uses a new channel, because an error closes the channel.
func (b *broker) do(f func(*amqp.Channel) error) {
	b.t.Helper()
	ch, err := b.conn.Channel()
	if err != nil {
		b.t.Fatal(err)
	}
	defer func() { _ = ch.Close() }()
	if err := f(ch); err != nil {
		b.t.Error(err)
	}
}

func (b *broker) publish(key string, bodies ...string) {
	b.t.Helper()
	b.do(func(ch *amqp.Channel) error {
		if err := ch.Confirm(false); err != nil {
			return err
		}
		for _, body := range bodies {
			sent, err := ch.PublishWithDeferredConfirm(b.topology.Exchange, key, true, false, amqp.Publishing{
				ContentType: "application/json", DeliveryMode: amqp.Persistent, Body: []byte(body),
			})
			if err != nil {
				return err
			}
			if !sent.Wait() {
				return errors.New("the test message was not saved")
			}
		}
		return nil
	})
}

// ready is the number of messages in a queue that no consumer has.
func (b *broker) ready(name string) (n int) {
	b.t.Helper()
	b.do(func(ch *amqp.Channel) error {
		q, err := ch.QueueDeclarePassive(name, true, false, false, false, nil)
		n = q.Messages
		return err
	})
	return n
}

// get takes one message out of a queue.
func (b *broker) get(name string) (d amqp.Delivery) {
	b.t.Helper()
	eventually(b.t, "a message in "+name, func() (ok bool) {
		b.do(func(ch *amqp.Channel) (err error) {
			d, ok, err = ch.Get(name, true)
			return err
		})
		return ok
	})
	return d
}

func eventually(t *testing.T, what string, check func() bool) {
	t.Helper()
	for end := time.Now().Add(patience); !check(); time.Sleep(10 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("did not happen: %s", what)
		}
	}
}

func receive[T any](t *testing.T, what string, c <-chan T) (v T) {
	t.Helper()
	select {
	case v = <-c:
	case <-time.After(patience):
		t.Fatalf("did not happen: %s", what)
	}
	return v
}

type running struct {
	*Consumer
	stop func() // stops the consumer and waits for Run
}

// start runs a consumer with short waits. change can be nil.
func (b *broker) start(address string, h Handlers, workers int, change func(*Consumer)) *running {
	b.t.Helper()
	none := func(context.Context, Message) error { return nil }
	if h.Article == nil {
		h.Article = none
	}
	if h.Check == nil {
		h.Check = none
	}
	c, err := New(address, b.topology, h, workers, slog.New(slog.NewTextHandler(b.logs, nil)))
	if err != nil {
		b.t.Fatal(err)
	}
	c.firstDelay, c.maxDelay = 20*time.Millisecond, 100*time.Millisecond
	if change != nil {
		change(c)
	}
	ctx, cancel := context.WithCancel(b.t.Context())
	done := make(chan error, 1)
	go func() { done <- c.Run(ctx) }()
	stop := sync.OnceFunc(func() {
		cancel()
		if err := receive(b.t, "Run returns", done); err != nil {
			b.t.Errorf("Run: %v", err)
		}
		if c.Connected() {
			b.t.Error("still connected after the stop")
		}
	})
	b.t.Cleanup(stop)
	return &running{c, stop}
}

func (b *broker) startConnected(h Handlers, workers int, change func(*Consumer)) *running {
	b.t.Helper()
	r := b.start(brokerURL(), h, workers, change)
	eventually(b.t, "connected", r.Connected)
	return r
}

func TestDefaultTopology(t *testing.T) {
	if got, want := DefaultTopology(), (Topology{"news", "raw", "checks", "failed"}); got != want {
		t.Errorf("got %+v", got)
	}
}

func TestNewRefusesABadAddress(t *testing.T) {
	for _, address := range []string{"", "http://a", "amqp://guest:hidden@host:port/", "amqp://guest:hid den@host/"} {
		_, err := New(address, DefaultTopology(), Handlers{}, 1, slog.New(slog.DiscardHandler))
		if err == nil {
			t.Errorf("no error for %q", address)
		} else if strings.Contains(err.Error(), "hid") {
			t.Errorf("the error shows the password: %v", err)
		}
	}
}

func TestDelayDoublesUpToTheLimit(t *testing.T) {
	c, err := New(brokerURL(), DefaultTopology(), Handlers{}, 0, slog.New(slog.DiscardHandler))
	if err != nil {
		t.Fatal(err)
	}
	if c.workers != 1 {
		t.Errorf("%d workers", c.workers)
	}
	var got []string
	for d := c.firstDelay; len(got) < 7; d = c.next(d) {
		got = append(got, d.String())
	}
	if want := "1s 2s 4s 8s 16s 30s 30s"; strings.Join(got, " ") != want {
		t.Errorf("got %v", got)
	}
}

func TestMessagesReachTheirHandler(t *testing.T) {
	b := newBroker(t)
	articles, checks := make(chan Message, 5), make(chan Message, 5)
	r := b.startConnected(Handlers{
		Article: func(_ context.Context, m Message) error { articles <- m; return nil },
		Check:   func(_ context.Context, m Message) error { checks <- m; return nil },
	}, 2, nil)
	b.publish("article.abola", "one")
	b.publish("check.record", "two")

	if m := receive(t, "the article", articles); string(m.Body) != "one" || m.RoutingKey != "article.abola" || m.Redelivered {
		t.Errorf("got %+v", m)
	}
	if m := receive(t, "the check", checks); string(m.Body) != "two" || m.RoutingKey != "check.record" {
		t.Errorf("got %+v", m)
	}
	r.stop()
	if len(articles)+len(checks) != 0 {
		t.Error("a message came twice")
	}
	for _, name := range []string{b.topology.Raw, b.topology.Checks, b.topology.Failed} {
		if n := b.ready(name); n != 0 {
			t.Errorf("%d messages are left in %s", n, name)
		}
	}
}

func TestMessagesWaitForTheConsumer(t *testing.T) {
	b := newBroker(t)
	b.startConnected(Handlers{}, 1, nil).stop()
	b.publish("article.abola", "one", "two")
	got := make(chan string, 5)
	b.startConnected(Handlers{Article: func(_ context.Context, m Message) error {
		got <- string(m.Body)
		return nil
	}}, 1, nil)
	if one, two := receive(t, "one", got), receive(t, "two", got); one != "one" || two != "two" {
		t.Errorf("got %q and %q", one, two)
	}
}

func TestNumberOfWorkers(t *testing.T) {
	b := newBroker(t)
	var articles, checks atomic.Int32
	release := make(chan struct{})
	block := func(n *atomic.Int32) Handler {
		return func(context.Context, Message) error {
			n.Add(1)
			<-release
			return nil
		}
	}
	r := b.startConnected(Handlers{Article: block(&articles), Check: block(&checks)}, 3, nil)
	b.publish("article.abola", make([]string, 10)...)
	b.publish("check.abola", make([]string, 5)...)
	eventually(t, "all workers are busy", func() bool { return articles.Load() == 3 && checks.Load() == 1 })
	// 6 articles and 2 checks are with the consumer, and the others can go to another pod.
	eventually(t, "the limit of messages", func() bool {
		return b.ready(b.topology.Raw) == 4 && b.ready(b.topology.Checks) == 3
	})
	if articles.Load() != 3 || checks.Load() != 1 {
		t.Errorf("%d articles and %d checks at the same time", articles.Load(), checks.Load())
	}
	close(release)
	eventually(t, "all are handled", func() bool { return articles.Load() == 10 && checks.Load() == 5 })
	r.stop()
	if n := b.ready(b.topology.Raw) + b.ready(b.topology.Checks); n != 0 {
		t.Errorf("%d messages came back", n)
	}
}

func TestRejectedMessageMovesToFailed(t *testing.T) {
	b := newBroker(t)
	r := b.startConnected(Handlers{
		Article: func(context.Context, Message) error { return fmt.Errorf("%w: url is missing", news.ErrRejected) },
		Check: func(context.Context, Message) error {
			return fmt.Errorf("%w: %s", news.ErrRejected, strings.Repeat("é", 600))
		},
	}, 1, nil)
	const body = "{\"broken\": \x00\xff"
	b.publish("article.abola", body)

	d := b.get(b.topology.Failed)
	if string(d.Body) != body {
		t.Errorf("the body is %q", d.Body)
	}
	if d.Headers["x-reason"] != "rejected: url is missing" || d.Headers["x-routing-key"] != "article.abola" {
		t.Errorf("the headers are %v", d.Headers)
	}
	if d.DeliveryMode != amqp.Persistent || d.ContentType != "application/json" {
		t.Errorf("delivery mode %d, content type %q", d.DeliveryMode, d.ContentType)
	}

	b.publish("check.abola", "x")
	reason, _ := b.get(b.topology.Failed).Headers["x-reason"].(string)
	if want := "rejected: " + strings.Repeat("é", 490); reason != want {
		t.Errorf("the long reason is %q", reason)
	}

	r.stop()
	if n := b.ready(b.topology.Raw) + b.ready(b.topology.Checks) + b.ready(b.topology.Failed); n != 0 {
		t.Errorf("%d messages are left", n)
	}
	if strings.Contains(b.logs.String(), "broken") {
		t.Error("the log has the body")
	}
}

func TestPanicMovesTheMessageToFailed(t *testing.T) {
	b := newBroker(t)
	handled := make(chan string, 1)
	b.startConnected(Handlers{Article: func(_ context.Context, m Message) error {
		if string(m.Body) == "bad" {
			panic("private words")
		}
		handled <- string(m.Body)
		return nil
	}}, 1, nil)
	b.publish("article.abola", "bad", "good")
	if d := b.get(b.topology.Failed); string(d.Body) != "bad" || d.Headers["x-reason"] != "rejected: panic in the handler (string)" {
		t.Errorf("got %q with %v", d.Body, d.Headers)
	}
	if got := receive(t, "the next message", handled); got != "good" {
		t.Errorf("got %q", got)
	}
	if log := b.logs.String(); !strings.Contains(log, "panic in a handler") || strings.Contains(log, "private words") {
		t.Errorf("the log: %s", log)
	}
}

func TestTemporaryErrorIsTriedAgain(t *testing.T) {
	b := newBroker(t)
	var calls atomic.Int32
	var redelivered atomic.Bool
	others := make(chan string, 1)
	r := b.startConnected(Handlers{Article: func(_ context.Context, m Message) error {
		if string(m.Body) == "other" {
			others <- "other"
			return nil
		}
		redelivered.CompareAndSwap(false, m.Redelivered)
		if calls.Add(1) < 4 {
			return errors.New("the database is away")
		}
		return nil
	}}, 2, nil)
	b.publish("article.abola", "slow", "other")
	receive(t, "the other message does not wait", others)
	eventually(t, "the 4th try", func() bool { return calls.Load() == 4 })
	r.stop()
	if redelivered.Load() {
		t.Error("the message went back to RabbitMQ between the tries")
	}
	if n := b.ready(b.topology.Raw) + b.ready(b.topology.Failed); n != 0 || calls.Load() != 4 {
		t.Errorf("%d messages are left after %d calls", n, calls.Load())
	}
	// A second confirm of the same message would close the channel.
	if strings.Contains(b.logs.String(), "not connected") {
		t.Error("the connection was lost")
	}
}

func TestTryThatHangsIsTriedAgain(t *testing.T) {
	b := newBroker(t)
	var calls atomic.Int32
	r := b.startConnected(Handlers{Article: func(ctx context.Context, _ Message) error {
		switch calls.Add(1) {
		case 1:
			<-ctx.Done()
			return ctx.Err()
		case 2:
			<-ctx.Done()
			// Also when the handler blames the message.
			return fmt.Errorf("%w: %w", news.ErrRejected, ctx.Err())
		default:
			return ctx.Err() // each try has its own limit
		}
	}}, 1, func(c *Consumer) {
		if c.tryLimit != 2*time.Minute {
			t.Errorf("the default limit is %v", c.tryLimit)
		}
		c.tryLimit = 200 * time.Millisecond
	})
	b.publish("article.abola", "one")
	eventually(t, "the 3rd try", func() bool { return calls.Load() == 3 })
	r.stop()
	if n := b.ready(b.topology.Raw) + b.ready(b.topology.Failed); n != 0 || calls.Load() != 3 {
		t.Errorf("%d messages are left after %d calls", n, calls.Load())
	}
	if log := b.logs.String(); strings.Count(log, "message not saved yet") != 2 || strings.Contains(log, "not connected") {
		t.Error("the log does not show two normal new tries")
	}
}

func TestStopLetsARunningHandlerFinish(t *testing.T) {
	b := newBroker(t)
	started, release := make(chan struct{}, 5), make(chan struct{})
	var finished, cancelled atomic.Int32
	r := b.startConnected(Handlers{Article: func(ctx context.Context, _ Message) error {
		started <- struct{}{}
		<-release
		if ctx.Err() != nil {
			cancelled.Add(1)
		}
		finished.Add(1)
		return nil
	}}, 1, nil)
	b.publish("article.abola", "one", "two", "three")
	receive(t, "the handler starts", started)

	stopped := make(chan struct{})
	go func() { r.stop(); close(stopped) }()
	eventually(t, "the stop begins", func() bool { return !r.Connected() })
	select {
	case <-stopped:
		t.Error("Run did not wait for the handler")
	case <-time.After(50 * time.Millisecond):
	}
	close(release)
	receive(t, "the stop ends", stopped)

	if finished.Load() != 1 || cancelled.Load() != 0 {
		t.Errorf("%d handlers finished, %d with a cancelled context", finished.Load(), cancelled.Load())
	}
	eventually(t, "the 2 other messages are back", func() bool { return b.ready(b.topology.Raw) == 2 })
}

func TestStopGivesUpOnASlowHandler(t *testing.T) {
	for name, listens := range map[string]bool{"that notices its context": true, "that ignores its context": false} {
		t.Run(name, func(t *testing.T) {
			b := newBroker(t)
			started, release := make(chan struct{}, 1), make(chan struct{})
			defer close(release)
			r := b.startConnected(Handlers{Article: func(ctx context.Context, _ Message) error {
				started <- struct{}{}
				if listens {
					<-ctx.Done()
					return ctx.Err()
				}
				<-release
				return nil
			}}, 1, func(c *Consumer) { c.stopLimit, c.exitLimit = 50*time.Millisecond, 50*time.Millisecond })
			b.publish("article.abola", "one")
			receive(t, "the handler starts", started)
			r.stop()
			eventually(t, "the message is back", func() bool { return b.ready(b.topology.Raw) == 1 })
			if n := b.ready(b.topology.Failed); n != 0 {
				t.Error("the message is in the failed queue")
			}
		})
	}
}

func TestStopDuringAWaitGivesTheMessageBack(t *testing.T) {
	b := newBroker(t)
	called := make(chan struct{}, 1)
	r := b.startConnected(Handlers{Article: func(context.Context, Message) error {
		called <- struct{}{}
		return errors.New("the database is away")
	}}, 1, func(c *Consumer) { c.firstDelay = time.Hour })
	b.publish("article.abola", "one")
	receive(t, "the first try", called)
	r.stop()
	eventually(t, "the message is back", func() bool { return b.ready(b.topology.Raw) == 1 })
	if d := b.get(b.topology.Raw); string(d.Body) != "one" || !d.Redelivered {
		t.Errorf("got %q, redelivered %v", d.Body, d.Redelivered)
	}
}

func proxied(t *testing.T) (*testnet.Proxy, string) {
	t.Helper()
	u, err := url.Parse(brokerURL())
	if err != nil {
		t.Fatal(err)
	}
	p := testnet.NewProxy(t, u.Host)
	u.Host = p.Addr()
	return p, u.String()
}

func TestReconnectLosesNothing(t *testing.T) {
	b := newBroker(t)
	proxy, address := proxied(t)
	var mu sync.Mutex
	saved := map[string]int{}
	started, release := make(chan struct{}, 10), make(chan struct{})
	r := b.start(address, Handlers{Article: func(_ context.Context, m Message) error {
		if string(m.Body) == "during" && !m.Redelivered {
			started <- struct{}{}
			<-release
		}
		mu.Lock()
		defer mu.Unlock()
		saved[string(m.Body)]++
		return nil
	}}, 2, nil)
	eventually(t, "connected", r.Connected)
	b.publish("article.abola", "before", "during")
	receive(t, "a handler runs", started)

	proxy.Cut()
	eventually(t, "the loss is noticed", func() bool { return !r.Connected() })
	b.publish("article.abola", "after")
	close(release)
	time.Sleep(50 * time.Millisecond) // some tries without success
	if r.Connected() {
		t.Error("connected through a cut line")
	}
	proxy.Restore()

	eventually(t, "connected again", r.Connected)
	eventually(t, "all messages are saved", func() bool {
		mu.Lock()
		defer mu.Unlock()
		// The confirm of "during" was lost, so it must arrive again.
		return saved["before"] >= 1 && saved["during"] == 2 && saved["after"] == 1
	})
	r.stop()
	if n := b.ready(b.topology.Raw) + b.ready(b.topology.Failed); n != 0 {
		t.Errorf("%d messages are left", n)
	}
}

func TestLostConnectionEndsAWait(t *testing.T) {
	b := newBroker(t)
	proxy, address := proxied(t)
	calls := make(chan bool, 5)
	r := b.start(address, Handlers{Article: func(_ context.Context, m Message) error {
		calls <- m.Redelivered
		if m.Redelivered {
			return nil
		}
		return errors.New("the database is away")
	}}, 1, func(c *Consumer) { c.firstDelay, c.maxDelay = time.Second, time.Second })
	eventually(t, "connected", r.Connected)
	b.publish("article.abola", "one")
	receive(t, "the first try", calls)
	proxy.Cut()
	eventually(t, "the loss is noticed", func() bool { return !r.Connected() })
	proxy.Restore()
	if !receive(t, "the message comes again", calls) {
		t.Error("the handler was called again without a connection")
	}
}

func TestStartWithoutRabbitMQ(t *testing.T) {
	b := newBroker(t)
	proxy, address := proxied(t)
	proxy.Cut()
	r := b.start(address, Handlers{}, 1, nil)
	eventually(t, "a log line", func() bool { return strings.Contains(b.logs.String(), "not connected to RabbitMQ") })
	if r.Connected() {
		t.Error("connected")
	}
	proxy.Restore()
	eventually(t, "connected", r.Connected)
	if strings.Contains(b.logs.String(), "guest") {
		t.Error("the log shows the sign-in")
	}
}

func TestStopWhileRabbitMQDoesNotAnswer(t *testing.T) {
	b := newBroker(t)
	// Declare the names, because the end of the test deletes them.
	b.startConnected(Handlers{}, 1, nil).stop()
	silent, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = silent.Close() }()
	r := b.start("amqp://"+silent.Addr().String(), Handlers{}, 1, nil)
	conn, err := silent.Accept()
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()
	begin := time.Now()
	r.stop()
	if took := time.Since(begin); took > connectLimit/2 {
		t.Errorf("the stop took %v", took)
	}
}

func TestFailedQueueIsMissing(t *testing.T) {
	b := newBroker(t)
	b.startConnected(Handlers{Article: func(context.Context, Message) error {
		return fmt.Errorf("%w: no title", news.ErrRejected)
	}}, 1, nil)
	b.do(func(ch *amqp.Channel) error {
		_, err := ch.QueueDelete(b.topology.Failed, false, false, false)
		return err
	})
	b.publish("article.abola", "one")
	// The new connection creates the queue again.
	eventually(t, "the problem is noticed", func() bool { return strings.Contains(b.logs.String(), "the queue does not exist") })
	eventually(t, "the queue is back", func() bool { return strings.Count(b.logs.String(), "connected to RabbitMQ") >= 3 })
	if d := b.get(b.topology.Failed); string(d.Body) != "one" {
		t.Errorf("got %q", d.Body)
	}
}

func TestDeletedQueueIsCreatedAgain(t *testing.T) {
	b := newBroker(t)
	got := make(chan string, 1)
	r := b.startConnected(Handlers{Article: func(_ context.Context, m Message) error {
		got <- string(m.Body)
		return nil
	}}, 1, nil)
	b.do(func(ch *amqp.Channel) error {
		_, err := ch.QueueDelete(b.topology.Raw, false, false, false)
		return err
	})
	eventually(t, "the loss is noticed", func() bool { return strings.Contains(b.logs.String(), "was deleted") })
	eventually(t, "connected again", r.Connected)
	b.publish("article.abola", "one")
	receive(t, "the message", got)
}

func TestQueueWithOtherSettings(t *testing.T) {
	b := newBroker(t)
	b.do(func(ch *amqp.Channel) error {
		_, err := ch.QueueDeclare(b.topology.Raw, true, false, false, false, amqp.Table{"x-max-length": 5})
		return err
	})
	r := b.start(brokerURL(), Handlers{}, 1, nil)
	eventually(t, "a clear log line", func() bool {
		log := b.logs.String()
		return strings.Contains(log, "already exists with other settings") && strings.Contains(log, b.topology.Raw)
	})
	if r.Connected() {
		t.Error("connected")
	}
	b.do(func(ch *amqp.Channel) error {
		_, err := ch.QueueDelete(b.topology.Raw, false, false, false)
		return err
	})
	eventually(t, "connected", r.Connected)
}
