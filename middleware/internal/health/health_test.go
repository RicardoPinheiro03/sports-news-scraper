package health

import (
	"context"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"testing/synctest"
	"time"
)

func check(name string, optional bool, err error) Check {
	return Check{Name: name, Optional: optional, Run: func(context.Context) error { return err }}
}

func get(t *testing.T, h http.Handler, path string) (int, string) {
	t.Helper()
	w := httptest.NewRecorder()
	h.ServeHTTP(w, httptest.NewRequestWithContext(t.Context(), http.MethodGet, path, nil))
	return w.Code, strings.TrimSpace(w.Body.String())
}

func TestReady(t *testing.T) {
	away := errors.New("dial db.internal as admin: refused")
	for name, tt := range map[string]struct {
		checks []Check
		code   int
		body   string
	}{
		"all there":     {[]Check{check("postgresql", false, nil), check("redis", true, nil)}, 200, `{"ready":true,"missing":[]}`},
		"optional away": {[]Check{check("postgresql", false, nil), check("redis", true, away)}, 200, `{"ready":true,"missing":["redis"]}`},
		"one away":      {[]Check{check("postgresql", false, away), check("rabbitmq", false, nil)}, 503, `{"ready":false,"missing":["postgresql"]}`},
		"all away":      {[]Check{check("postgresql", false, away), check("redis", true, away)}, 503, `{"ready":false,"missing":["postgresql","redis"]}`},
	} {
		t.Run(name, func(t *testing.T) {
			h := Handler(tt.checks...)
			if code, body := get(t, h, "/readyz"); code != tt.code || body != tt.body {
				t.Errorf("readyz: got %d %s", code, body)
			}
			if code, body := get(t, h, "/healthz"); code != 200 || body != "ok" {
				t.Errorf("healthz: got %d %s", code, body)
			}
		})
	}
}

func TestSlowPartIsMissing(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		start := time.Now()
		slow := Check{Name: "postgresql", Run: func(ctx context.Context) error {
			<-ctx.Done()
			return ctx.Err()
		}}
		code, _ := get(t, Handler(slow, slow), "/readyz")
		if took := time.Since(start); code != 503 || took != limit {
			t.Errorf("got %d after %s", code, took)
		}
	})
}

func TestAsk(t *testing.T) {
	good := httptest.NewServer(Handler(check("postgresql", false, errors.New("away"))))
	defer good.Close()
	addr := good.Listener.Addr().String()
	_, port, err := net.SplitHostPort(addr)
	if err != nil {
		t.Fatal(err)
	}
	for _, a := range []string{addr, ":" + port, "0.0.0.0:" + port, "[::]:" + port} {
		if err := Ask(t.Context(), a); err != nil {
			t.Errorf("%s: %v", a, err)
		}
	}
	bad := httptest.NewServer(http.NotFoundHandler())
	badAddr := bad.Listener.Addr().String()
	if err := Ask(t.Context(), badAddr); err == nil {
		t.Error("no error for the answer 404")
	}
	bad.Close()
	if err := Ask(t.Context(), badAddr); err == nil {
		t.Error("no error for a stopped server")
	}
	if err := Ask(t.Context(), "no port"); err == nil {
		t.Error("no error for a bad address")
	}
}
