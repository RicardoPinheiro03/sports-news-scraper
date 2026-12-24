// Package health tells Docker or Kubernetes if the middleware runs and if it can work.
package health

import (
	"context"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"sync"
	"time"
)

const limit = 2 * time.Second // for all checks of one request

// Check looks at one part that the middleware needs.
type Check struct {
	Name string
	// Optional means that the middleware can work without it.
	Optional bool
	Run      func(ctx context.Context) error
}

type answer struct {
	Ready bool `json:"ready"`
	// Missing has only the names. An error could show an address or a user to a stranger.
	Missing []string `json:"missing"`
}

// Handler serves two addresses:
//   - /healthz is always 200, so it says only that the program runs.
//   - /readyz is 200 when all parts answer that are not optional, and otherwise 503.
func Handler(checks ...Check) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("ok\n"))
	})
	mux.HandleFunc("GET /readyz", func(w http.ResponseWriter, r *http.Request) {
		a := look(r.Context(), checks)
		w.Header().Set("Content-Type", "application/json")
		w.Header().Set("Cache-Control", "no-store")
		if !a.Ready {
			w.WriteHeader(http.StatusServiceUnavailable)
		}
		_ = json.NewEncoder(w).Encode(a)
	})
	return mux
}

func look(ctx context.Context, checks []Check) answer {
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	failed := make([]bool, len(checks))
	var running sync.WaitGroup
	for i, c := range checks {
		running.Go(func() { failed[i] = c.Run(ctx) != nil })
	}
	running.Wait()

	a := answer{Ready: true, Missing: []string{}}
	for i, c := range checks {
		if failed[i] {
			a.Missing = append(a.Missing, c.Name)
			a.Ready = a.Ready && c.Optional
		}
	}
	return a
}

// Ask calls /healthz of the middleware that listens on addr, on this computer.
func Ask(ctx context.Context, addr string) error {
	host, port, err := net.SplitHostPort(addr)
	if err != nil {
		return err
	}
	if ip := net.ParseIP(host); host == "" || (ip != nil && ip.IsUnspecified()) {
		host = "localhost" // the server listens on all addresses
	}
	ctx, cancel := context.WithTimeout(ctx, limit)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, "http://"+net.JoinHostPort(host, port)+"/healthz", nil)
	if err != nil {
		return err
	}
	// Not the default client, because that one can use a proxy.
	client := &http.Client{Transport: &http.Transport{DisableKeepAlives: true}}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer func() { _ = resp.Body.Close() }()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("the answer is %s", resp.Status)
	}
	return nil
}
