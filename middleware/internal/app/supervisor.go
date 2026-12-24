package app

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"runtime/debug"
	"time"
)

// Docker and Kubernetes kill a program that takes too long to stop. The consumer needs up to
// 22 seconds and the cleaner up to 15, so the cleaner does not always wait for the consumer.
const (
	turnLimit = 8 * time.Second // then the next part is asked to stop too
	stopLimit = 23 * time.Second
)

// supervisor runs the parts of the program. When one ends by itself, all others must stop
// too: Docker then starts a complete program again, and not a half one goes on.
type supervisor struct {
	ctx  context.Context
	fail context.CancelCauseFunc
	log  *slog.Logger
}

// part is one running part of the program.
type part struct {
	name   string
	cancel context.CancelFunc
	done   chan struct{}
}

// partError says which part ended by itself.
type partError struct {
	name string
	err  error
}

func (e *partError) Error() string { return e.name + ": " + e.err.Error() }
func (e *partError) Unwrap() error { return e.err }

// newSupervisor also gives a context that ends with ctx, or when a part fails.
func newSupervisor(ctx context.Context, log *slog.Logger) (*supervisor, context.Context) {
	ctx, fail := context.WithCancelCause(ctx)
	return &supervisor{ctx: ctx, fail: fail, log: log}, ctx
}

// start runs a part until stop is called for it. Its context does not end earlier, so that
// the parts can stop one after the other.
func (s *supervisor) start(name string, run func(context.Context) error) *part {
	ctx, cancel := context.WithCancel(context.WithoutCancel(s.ctx))
	p := &part{name: name, cancel: cancel, done: make(chan struct{})}
	go func() {
		defer close(p.done)
		err := s.guard(ctx, run)
		if err == nil && ctx.Err() == nil {
			err = errors.New("stopped by itself")
		}
		if err != nil {
			s.fail(&partError{name, err})
		}
	}()
	return p
}

func (s *supervisor) guard(ctx context.Context, run func(context.Context) error) (err error) {
	defer func() {
		if p := recover(); p != nil {
			// The value of the panic can contain article text. Its type and the stack do not.
			s.log.Error("panic", "type", fmt.Sprintf("%T", p), "stack", string(debug.Stack()))
			err = fmt.Errorf("panic (%T)", p)
		}
	}()
	return run(ctx)
}

// stop ends the parts, one after the other. It returns when all have ended, or after the
// limit. What is not finished then runs again after the next start.
func (s *supervisor) stop(parts ...*part) {
	limit, cancel := context.WithTimeout(context.Background(), stopLimit)
	defer cancel()
	for _, p := range parts {
		p.cancel()
		select {
		case <-p.done:
		case <-time.After(turnLimit):
		case <-limit.Done():
		}
	}
	for _, p := range parts {
		select {
		case <-p.done:
			continue
		default:
		}
		select {
		case <-p.done:
		case <-limit.Done():
			s.log.Error("a part did not stop in time", "part", p.name)
			return
		}
	}
}

// err is the problem of the first part that failed, or nil after a normal stop.
func (s *supervisor) err() error {
	if failed, ok := errors.AsType[*partError](context.Cause(s.ctx)); ok {
		return failed
	}
	return nil
}
