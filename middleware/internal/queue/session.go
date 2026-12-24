package queue

import (
	"context"
	"errors"
	"fmt"
	"net"
	"runtime/debug"
	"sync"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

const (
	connectLimit = 10 * time.Second
	closeLimit   = 5 * time.Second
	heartbeat    = 10 * time.Second
	consumerTag  = "middleware"
	maxReason    = 500 // characters
)

// session is one connection to RabbitMQ.
type session struct {
	*Consumer
	conn   *amqp.Connection
	socket net.Conn
	raw    *amqp.Channel
	checks *amqp.Channel
	failed *amqp.Channel
	lost   chan error // the first problem that ends the session

	publishing sync.Mutex // one message at a time, so that a return belongs to it
	returns    chan amqp.Return
}

// session connects and handles messages until ctx is cancelled or the connection is lost.
// connected is true when it could start to receive messages.
func (c *Consumer) session(ctx context.Context) (connected bool, err error) {
	s := &session{Consumer: c, lost: make(chan error, 1), returns: make(chan amqp.Return, 1)}
	if err := s.connect(ctx); err != nil {
		return false, err
	}
	defer s.close()

	stopping, stop := context.WithCancel(ctx)
	defer stop()
	// Handlers get their own context, because they may finish their work after a stop.
	work, cancelWork := context.WithCancel(context.WithoutCancel(ctx))
	defer cancelWork()

	articles, err := s.consume(s.raw, c.topology.Raw, 2*c.workers)
	if err != nil {
		return false, err
	}
	checks, err := s.consume(s.checks, c.topology.Checks, 2)
	if err != nil {
		return false, err
	}

	var workers sync.WaitGroup
	for range c.workers {
		workers.Go(func() { s.work(stopping, work, articles, c.handlers.Article) })
	}
	workers.Go(func() { s.work(stopping, work, checks, c.handlers.Check) })
	c.connected.Store(true)
	c.log.Info("connected to RabbitMQ")

	select {
	case <-ctx.Done():
	case err = <-s.lost:
	}
	c.connected.Store(false)
	stop()
	// No answer is needed: closing the channel gives back everything that is not confirmed.
	_ = s.raw.Cancel(consumerTag, true)
	_ = s.checks.Cancel(consumerTag, true)

	finished := make(chan struct{})
	go func() {
		workers.Wait()
		close(finished)
	}()
	select {
	case <-finished:
	case <-time.After(c.stopLimit):
		c.log.Warn("a handler takes too long, so its message goes back to the queue")
		cancelWork()
		select {
		case <-finished:
		case <-time.After(c.exitLimit):
		}
	}
	return true, err
}

// connect opens the connection and creates the exchange and the queues.
func (s *session) connect(ctx context.Context) (err error) {
	// Until the end of connect, a stop simply breaks the connection.
	keep := func() bool { return true }
	properties := amqp.NewConnectionProperties()
	properties.SetClientConnectionName("middleware")
	s.conn, err = amqp.DialConfig(s.url, amqp.Config{
		Heartbeat:  heartbeat,
		Properties: properties,
		Dial: func(network, addr string) (net.Conn, error) {
			conn, err := (&net.Dialer{Timeout: connectLimit}).DialContext(ctx, network, addr)
			if err != nil {
				return nil, err
			}
			s.socket = conn
			keep = context.AfterFunc(ctx, func() { _ = conn.Close() })
			// For the sign-in. The library removes this limit after it.
			return conn, conn.SetDeadline(time.Now().Add(connectLimit))
		},
	})
	if err != nil {
		keep()
		return err
	}
	defer func() {
		if !keep() && err == nil {
			err = ctx.Err()
		}
		if err != nil {
			s.close()
		}
	}()

	s.watch("connection", s.conn.NotifyClose(make(chan *amqp.Error, 1)))
	for _, channel := range []**amqp.Channel{&s.raw, &s.checks, &s.failed} {
		ch, err := s.conn.Channel()
		if err != nil {
			return fmt.Errorf("open a channel: %w", err)
		}
		*channel = ch
		s.watch("channel", ch.NotifyClose(make(chan *amqp.Error, 1)))
	}
	if err := s.declare(); err != nil {
		return err
	}
	s.failed.NotifyReturn(s.returns)
	if err := s.failed.Confirm(false); err != nil {
		return fmt.Errorf("turn on confirms: %w", err)
	}
	return nil
}

func (s *session) declare() error {
	t := s.topology
	if err := s.raw.ExchangeDeclare(t.Exchange, amqp.ExchangeTopic, true, false, false, false, nil); err != nil {
		return declareError("exchange", t.Exchange, err)
	}
	// A quorum queue drops a message that comes back too often. In a long outage of the
	// database that would lose news.
	args := amqp.Table{amqp.QueueTypeArg: amqp.QueueTypeClassic}
	for _, name := range []string{t.Raw, t.Checks, t.Failed} {
		if _, err := s.raw.QueueDeclare(name, true, false, false, false, args); err != nil {
			return declareError("queue", name, err)
		}
	}
	for name, key := range map[string]string{t.Raw: "article.*", t.Checks: "check.*"} {
		if err := s.raw.QueueBind(name, key, t.Exchange, false, nil); err != nil {
			return fmt.Errorf("bind the queue %s: %w", name, err)
		}
	}
	return nil
}

func declareError(kind, name string, err error) error {
	if problem, ok := errors.AsType[*amqp.Error](err); ok && problem.Code == amqp.PreconditionFailed {
		return fmt.Errorf("the %s %q already exists with other settings, so delete it first: %w", kind, name, err)
	}
	return fmt.Errorf("declare the %s %q: %w", kind, name, err)
}

func (s *session) consume(ch *amqp.Channel, name string, prefetch int) (<-chan amqp.Delivery, error) {
	if err := ch.Qos(prefetch, 0, false); err != nil {
		return nil, fmt.Errorf("limit the queue %s: %w", name, err)
	}
	cancelled := ch.NotifyCancel(make(chan string, 1))
	go func() {
		if _, ok := <-cancelled; ok {
			s.end(fmt.Errorf("the queue %s was deleted", name))
		}
	}()
	deliveries, err := ch.Consume(name, consumerTag, false, false, false, false, nil)
	if err != nil {
		return nil, fmt.Errorf("read the queue %s: %w", name, err)
	}
	return deliveries, nil
}

// watch ends the session when RabbitMQ or the network closes something. The library closes
// the Go channel at the end, so the goroutine always ends.
func (s *session) watch(what string, closed <-chan *amqp.Error) {
	go func() {
		if problem := <-closed; problem != nil {
			s.end(fmt.Errorf("the %s was closed: %w", what, problem))
		}
	}()
}

func (s *session) end(err error) {
	select {
	case s.lost <- err:
	default: // it already ends
	}
}

// close gives back all messages that are not confirmed.
func (s *session) close() {
	// Without this limit, a dead network could block it for a long time.
	timer := time.AfterFunc(closeLimit, func() { _ = s.socket.Close() })
	defer timer.Stop()
	// Errors here only mean that it is closed already.
	for _, ch := range []*amqp.Channel{s.raw, s.checks, s.failed} {
		if ch != nil {
			_ = ch.Close()
		}
	}
	_ = s.conn.Close()
}

func (s *session) work(stopping, work context.Context, deliveries <-chan amqp.Delivery, h Handler) {
	for {
		select {
		case <-stopping.Done():
			return
		case d, ok := <-deliveries:
			if !ok || stopping.Err() != nil {
				return
			}
			s.handle(stopping, work, d, h)
		}
	}
}

// handle returns when the message is confirmed, or when the session ends. Then RabbitMQ
// sends the message again.
func (s *session) handle(stopping, work context.Context, d amqp.Delivery, h Handler) {
	log := s.log.With("routing_key", d.RoutingKey)
	delay := s.firstDelay
	for {
		err := s.call(work, d, h)
		if err == nil {
			s.confirm(d)
			return
		}
		if errors.Is(err, news.ErrRejected) {
			log.Error("message moves to the failed queue", "error", err)
			if err := s.moveToFailed(work, d, err); err != nil {
				s.end(fmt.Errorf("move a message to the queue %s: %w", s.topology.Failed, err))
				return
			}
			s.confirm(d)
			return
		}
		if stopping.Err() != nil {
			log.Warn("message goes back to the queue", "error", err)
			return
		}
		log.Warn("message not saved yet", "error", err, "next_try_in", delay)
		if !wait(stopping, delay) {
			return
		}
		delay = s.next(delay)
	}
}

// call calls the handler once, with a time limit. Without the limit, one call that hangs would
// block its worker until the next start.
func (s *session) call(ctx context.Context, d amqp.Delivery, h Handler) (err error) {
	defer func() {
		if p := recover(); p != nil {
			// The value of the panic can contain article text. Its type and the stack do not.
			kind := fmt.Sprintf("%T", p)
			s.log.Error("panic in a handler", "type", kind, "stack", string(debug.Stack()))
			err = fmt.Errorf("%w: panic in the handler (%s)", news.ErrRejected, kind)
		}
	}()
	ctx, cancel := context.WithTimeout(ctx, s.tryLimit)
	defer cancel()
	err = h(ctx, Message{Body: d.Body, RoutingKey: d.RoutingKey, Redelivered: d.Redelivered})
	if errors.Is(ctx.Err(), context.DeadlineExceeded) && errors.Is(err, context.DeadlineExceeded) {
		// Only the text of err, so that it is never ErrRejected: the message itself can be fine.
		return fmt.Errorf("the handler took longer than %s: %s", s.tryLimit, err.Error())
	}
	return err
}

func (s *session) confirm(d amqp.Delivery) {
	if err := d.Ack(false); err != nil {
		s.end(fmt.Errorf("confirm a message: %w", err))
	}
}

// moveToFailed returns nil only when RabbitMQ has saved the message in the failed queue.
func (s *session) moveToFailed(ctx context.Context, d amqp.Delivery, reason error) error {
	s.publishing.Lock()
	defer s.publishing.Unlock()
	confirmation, err := s.failed.PublishWithDeferredConfirm("", s.topology.Failed, true, false, amqp.Publishing{
		Headers:      amqp.Table{"x-reason": cut(reason.Error(), maxReason), "x-routing-key": d.RoutingKey},
		ContentType:  d.ContentType,
		DeliveryMode: amqp.Persistent,
		Body:         d.Body,
	})
	if err != nil {
		return err
	}
	saved, err := confirmation.WaitContext(ctx)
	if err != nil {
		return err
	}
	if !saved {
		return errors.New("RabbitMQ did not save it")
	}
	// RabbitMQ also confirms a message that no queue took, but it returns the message first.
	select {
	case _, returned := <-s.returns:
		if returned {
			return errors.New("the queue does not exist")
		}
	default:
	}
	return nil
}

func cut(text string, limit int) string {
	if runes := []rune(text); len(runes) > limit {
		return string(runes[:limit])
	}
	return text
}
