// Package testnet has a network helper for tests.
package testnet

import (
	"io"
	"net"
	"sync"
	"sync/atomic"
	"testing"
)

// Proxy forwards TCP connections to a real service. A test can cut it, to act like a
// service that stopped, without stopping the service for other tests.
type Proxy struct {
	target   string
	listener net.Listener
	running  sync.WaitGroup

	mu    sync.Mutex
	cut   bool
	conns map[net.Conn]*link
}

// link is one connection through the proxy, with its two sides.
type link struct{ frozen atomic.Bool }

// NewProxy starts a proxy to target ("host:port"). It stops at the end of the test.
func NewProxy(t testing.TB, target string) *Proxy {
	t.Helper()
	listener, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("start the proxy: %v", err)
	}
	p := &Proxy{target: target, listener: listener, conns: map[net.Conn]*link{}}
	p.running.Go(p.accept)
	t.Cleanup(func() {
		_ = listener.Close()
		p.Cut()
		p.running.Wait()
	})
	return p
}

// Addr is the address of the proxy, "127.0.0.1:port". It stays the same after Cut and Restore.
func (p *Proxy) Addr() string { return p.listener.Addr().String() }

// Cut drops all connections and closes each new one at once. The port stays taken, so that
// no other program can get it before Restore.
func (p *Proxy) Cut() {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.cut = true
	for c := range p.conns {
		_ = c.Close()
	}
	clear(p.conns)
}

// Freeze acts like a network that forgot the present connections: they stay open, but no byte
// and no close gets through any more. New connections work.
func (p *Proxy) Freeze() {
	p.mu.Lock()
	defer p.mu.Unlock()
	for _, l := range p.conns {
		l.frozen.Store(true)
	}
}

// Restore lets new connections through again.
func (p *Proxy) Restore() {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.cut = false
}

func (p *Proxy) accept() {
	for {
		client, err := p.listener.Accept()
		if err != nil {
			return
		}
		l := &link{}
		if !p.add(client, l) {
			continue
		}
		p.running.Go(func() { p.forward(client, l) })
	}
}

// add remembers a connection for Cut and Freeze. When the proxy is cut, it closes the connection.
func (p *Proxy) add(c net.Conn, l *link) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.cut {
		_ = c.Close()
		return false
	}
	p.conns[c] = l
	return true
}

func (p *Proxy) drop(c net.Conn) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delete(p.conns, c)
	_ = c.Close()
}

func (p *Proxy) forward(client net.Conn, l *link) {
	defer p.drop(client)
	server, err := net.Dial("tcp", p.target) //nolint:noctx // Cut and the end of the test close it.
	if err != nil {
		return
	}
	// A Cut during the dial has closed the client, and this must not stay open alone.
	if !p.add(server, l) {
		return
	}
	defer p.drop(server)

	var copies sync.WaitGroup
	copies.Go(func() { l.pipe(server, client) })
	copies.Go(func() { l.pipe(client, server) })
	copies.Wait()
}

// pipe copies until from has no more data, and then tells the other side. When the link is
// frozen, it reads on and throws everything away.
func (l *link) pipe(to, from net.Conn) {
	_, err := io.Copy(writer(func(b []byte) (int, error) {
		if l.frozen.Load() {
			return len(b), nil
		}
		return to.Write(b)
	}), from)
	if l.frozen.Load() {
		return // Cut and the end of the test close both sides
	}
	if tcp, ok := to.(*net.TCPConn); ok && err == nil {
		_ = tcp.CloseWrite()
		return
	}
	_ = to.Close()
	_ = from.Close()
}

type writer func([]byte) (int, error)

func (w writer) Write(b []byte) (int, error) { return w(b) }
