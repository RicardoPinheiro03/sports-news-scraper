package testnet

import (
	"bufio"
	"errors"
	"io"
	"net"
	"testing"
	"time"
)

// echo is a server that sends every byte back.
func echo(t *testing.T) string {
	t.Helper()
	l, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				_, _ = io.Copy(c, c)
				_ = c.Close()
			}()
		}
	}()
	return l.Addr().String()
}

func dial(t *testing.T, addr string) net.Conn {
	t.Helper()
	c, err := (&net.Dialer{}).DialContext(t.Context(), "tcp", addr)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = c.Close() })
	_ = c.SetDeadline(time.Now().Add(10 * time.Second))
	return c
}

func roundTrip(c net.Conn) error {
	if _, err := io.WriteString(c, "hello\n"); err != nil {
		return err
	}
	_, err := bufio.NewReader(c).ReadString('\n')
	return err
}

func TestProxyForwardsCutsAndRestores(t *testing.T) {
	p := NewProxy(t, echo(t))
	addr := p.Addr()

	before := dial(t, addr)
	if err := roundTrip(before); err != nil {
		t.Fatalf("before the cut: %v", err)
	}

	p.Cut()
	if err := roundTrip(before); err == nil {
		t.Error("an open connection still works after the cut")
	}
	if err := roundTrip(dial(t, addr)); err == nil {
		t.Error("a new connection works after the cut")
	}

	p.Restore()
	if p.Addr() != addr {
		t.Errorf("the address changed from %s to %s", addr, p.Addr())
	}
	if err := roundTrip(dial(t, addr)); err != nil {
		t.Errorf("after the restore: %v", err)
	}
}

func TestProxyPassesTheEndOfTheData(t *testing.T) {
	c := dial(t, NewProxy(t, echo(t)).Addr())
	if _, err := io.WriteString(c, "all of it"); err != nil {
		t.Fatal(err)
	}
	if err := c.(*net.TCPConn).CloseWrite(); err != nil {
		t.Fatal(err)
	}
	got, err := io.ReadAll(c)
	if err != nil || string(got) != "all of it" {
		t.Errorf("got %q, %v", got, err)
	}
}

func TestProxyWithoutATargetClosesTheConnection(t *testing.T) {
	l, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	_ = l.Close()
	if err := roundTrip(dial(t, NewProxy(t, l.Addr().String()).Addr())); err == nil {
		t.Error("the connection works without a target")
	}
}

func TestProxyFreezesOnlyThePresentConnections(t *testing.T) {
	p := NewProxy(t, echo(t))
	old := dial(t, p.Addr())
	if err := roundTrip(old); err != nil {
		t.Fatal(err)
	}
	p.Freeze()
	_ = old.SetDeadline(time.Now().Add(200 * time.Millisecond))
	var problem net.Error
	if err := roundTrip(old); !errors.As(err, &problem) || !problem.Timeout() {
		t.Errorf("got %v, want a connection that is open and silent", err)
	}
	if err := roundTrip(dial(t, p.Addr())); err != nil {
		t.Errorf("a new connection: %v", err)
	}
}
