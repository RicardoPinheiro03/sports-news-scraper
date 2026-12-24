// Package fakenormalizer is a small normalizer for tests. It keeps the contract of
// normalizer.proto, but it only knows very simple HTML.
package fakenormalizer

import (
	"context"
	"errors"
	"html"
	"net"
	"regexp"
	"strings"
	"sync"
	"time"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/health"
	healthpb "google.golang.org/grpc/health/grpc_health_v1"
	"google.golang.org/grpc/status"

	pb "github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizerpb"
)

var (
	blockTag = regexp.MustCompile(`(?is)<p\b[^>]*>(.*?)</p>|<h2\b[^>]*>(.*?)</h2>|` +
		`<blockquote\b[^>]*>(.*?)</blockquote>|<ul\b[^>]*>(.*?)</ul>|<ol\b[^>]*>(.*?)</ol>`)
	itemTag = regexp.MustCompile(`(?is)<li\b[^>]*>(.*?)</li>`)
	anyTag  = regexp.MustCompile(`(?s)<[^>]*>`)
)

// Server is the fake normalizer. It is safe for use by several goroutines.
type Server struct {
	pb.UnimplementedNormalizerServiceServer
	addr string

	mu       sync.Mutex
	grpc     *grpc.Server // nil when stopped
	calls    int
	last     *pb.NormalizeRequest
	err      error
	errTimes int // how many calls still fail, below 0 for all
	delay    time.Duration
	answer   *pb.NormalizeResponse
}

// New starts a fake normalizer on a free port of 127.0.0.1.
func New() (*Server, error) {
	s := &Server{addr: "127.0.0.1:0"}
	return s, s.Start()
}

// Addr is the address for the client. It stays the same after Stop and Start.
func (s *Server) Addr() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.addr
}

// Start starts the server again after Stop.
func (s *Server) Start() error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.grpc != nil {
		return errors.New("fakenormalizer: already started")
	}
	lis, err := (&net.ListenConfig{}).Listen(context.Background(), "tcp", s.addr)
	if err != nil {
		return err
	}
	s.addr = lis.Addr().String()
	s.grpc = grpc.NewServer()
	pb.RegisterNormalizerServiceServer(s.grpc, s)
	healthpb.RegisterHealthServer(s.grpc, health.NewServer())
	go func(g *grpc.Server) { _ = g.Serve(lis) }(s.grpc)
	return nil
}

// Stop cuts all connections and stops listening. Calls that run now fail.
func (s *Server) Stop() {
	s.mu.Lock()
	g := s.grpc
	s.grpc = nil
	s.mu.Unlock()
	if g != nil {
		g.Stop() // waits for the calls, so not under the lock
	}
}

// Calls is the number of calls that arrived.
func (s *Server) Calls() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.calls
}

// LastRequest is the newest request, or nil.
func (s *Server) LastRequest() *pb.NormalizeRequest {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.last
}

// SetError makes the next calls fail with err: as many as times, or all when times is
// below 0. A nil err stops this.
func (s *Server) SetError(err error, times int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.err, s.errTimes = err, times
}

// SetDelay makes each call wait before its answer.
func (s *Server) SetDelay(d time.Duration) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.delay = d
}

// SetAnswer replaces the answer of each call, for tests with a bad answer. Nil stops this.
func (s *Server) SetAnswer(answer *pb.NormalizeResponse) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.answer = answer
}

// Normalize is the gRPC method.
func (s *Server) Normalize(ctx context.Context, req *pb.NormalizeRequest) (*pb.NormalizeResponse, error) {
	s.mu.Lock()
	s.calls++
	s.last = req
	delay, answer := s.delay, s.answer
	var fail error
	if s.err != nil && s.errTimes != 0 {
		fail = s.err
		s.errTimes--
	}
	s.mu.Unlock()

	if delay > 0 {
		select {
		case <-time.After(delay):
		case <-ctx.Done():
			return nil, status.FromContextError(ctx.Err()).Err()
		}
	}
	if fail != nil {
		return nil, fail
	}
	if answer != nil {
		return answer, nil
	}
	return clean(req)
}

func clean(req *pb.NormalizeRequest) (*pb.NormalizeResponse, error) {
	title := plain(req.GetTitleRaw())
	if title == "" {
		return nil, status.Error(codes.InvalidArgument, "empty title")
	}
	resp := &pb.NormalizeResponse{Title: title}
	if req.ContentRaw == nil {
		return resp, nil
	}
	for _, m := range blockTag.FindAllStringSubmatch(req.GetContentRaw(), -1) {
		if b := block(m); b != nil {
			resp.Blocks = append(resp.Blocks, b)
		}
	}
	if len(resp.Blocks) == 0 && req.IsPremium != nil && !req.GetIsPremium() {
		return nil, status.Error(codes.FailedPrecondition, "no content")
	}
	return resp, nil
}

// block reads one match of blockTag. It returns nil for a block without text.
func block(m []string) *pb.Block {
	if list := m[4] + m[5]; list != "" {
		var items []string
		for _, li := range itemTag.FindAllStringSubmatch(list, -1) {
			if text := plain(li[1]); text != "" {
				items = append(items, text)
			}
		}
		if items == nil {
			return nil
		}
		return &pb.Block{Kind: &pb.Block_List{List: &pb.List{Items: items, Ordered: m[5] != ""}}}
	}
	if text := plain(m[1]); text != "" {
		return &pb.Block{Kind: &pb.Block_Paragraph{Paragraph: &pb.Paragraph{Text: text}}}
	}
	if text := plain(m[2]); text != "" {
		return &pb.Block{Kind: &pb.Block_Subheading{Subheading: &pb.Subheading{Text: text}}}
	}
	if text := plain(m[3]); text != "" {
		return &pb.Block{Kind: &pb.Block_Quote{Quote: &pb.Quote{Text: text}}}
	}
	return nil
}

func plain(s string) string {
	return strings.TrimSpace(html.UnescapeString(anyTag.ReplaceAllString(s, "")))
}
