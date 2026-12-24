// Package queue reads the messages of the scrapers from RabbitMQ. A message is confirmed only
// after its handler has saved it, so a crash at any moment does not lose news.
package queue

import (
	"context"
	"errors"
	"log/slog"
	"sync/atomic"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"
)

// Topology has the names of the exchange and the queues in contracts/README.md.
type Topology struct{ Exchange, Raw, Checks, Failed string }

// DefaultTopology has the names that the scrapers and the owner know.
func DefaultTopology() Topology {
	return Topology{Exchange: "news", Raw: "raw", Checks: "checks", Failed: "failed"}
}

// Message is one message from a scraper. All of it is untrusted.
type Message struct {
	Body        []byte
	RoutingKey  string
	Redelivered bool
}

// Handler saves one message. The result decides what happens to it:
//   - nil: the message is confirmed.
//   - an error that is news.ErrRejected: the message moves to the queue "failed".
//   - any other error: the handler is called again later, until it works.
//
// Each call has a time limit, and its context ends then. That is a temporary error too.
//
// The same message can arrive more than once. The error text goes to the logs and to the
// queue "failed", so it must not contain article text.
type Handler func(ctx context.Context, m Message) error

// Handlers has one handler for each queue.
type Handlers struct{ Article, Check Handler }

// Consumer reads the queues and calls the handlers.
type Consumer struct {
	url       string
	topology  Topology
	handlers  Handlers
	workers   int
	log       *slog.Logger
	connected atomic.Bool

	firstDelay time.Duration // the wait after the first error. It doubles after each one
	maxDelay   time.Duration
	tryLimit   time.Duration // how long one call of a handler may take
	stopLimit  time.Duration // how long a running handler may continue after a stop
	exitLimit  time.Duration // how long it may then take to notice its cancelled context
}

// New makes no connection. It returns an error only for a bad address. workers is how many
// articles are handled at the same time.
func New(url string, t Topology, h Handlers, workers int, log *slog.Logger) (*Consumer, error) {
	if _, err := amqp.ParseURI(url); err != nil {
		// The original error can contain the password.
		return nil, errors.New("the RabbitMQ address is not valid")
	}
	return &Consumer{
		url: url, topology: t, handlers: h, workers: max(workers, 1), log: log,
		firstDelay: time.Second, maxDelay: 30 * time.Second,
		tryLimit: 2 * time.Minute, stopLimit: 15 * time.Second, exitLimit: 2 * time.Second,
	}, nil
}

// Connected says if the consumer receives messages now.
func (c *Consumer) Connected() bool { return c.connected.Load() }

// Run reads messages until ctx is cancelled, and connects again after each problem. At the
// end it waits for the running handlers, gives all other messages back and returns nil.
func (c *Consumer) Run(ctx context.Context) error {
	delay := c.firstDelay
	for {
		connected, err := c.session(ctx)
		if ctx.Err() != nil {
			return nil
		}
		if connected {
			delay = c.firstDelay
		}
		c.log.Error("not connected to RabbitMQ", "error", err, "next_try_in", delay)
		if !wait(ctx, delay) {
			return nil
		}
		delay = c.next(delay)
	}
}

func (c *Consumer) next(delay time.Duration) time.Duration { return min(2*delay, c.maxDelay) }

// wait returns false when ctx ends first.
func wait(ctx context.Context, d time.Duration) bool {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return true
	}
}
