package fakenormalizer_test

import (
	"testing"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials/insecure"
	healthpb "google.golang.org/grpc/health/grpc_health_v1"
	"google.golang.org/grpc/status"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/fakenormalizer"
	pb "github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizerpb"
)

// The client package tests the normal answers. This covers the rest.
func TestServer(t *testing.T) {
	fake, err := fakenormalizer.New()
	if err != nil {
		t.Fatal(err)
	}
	defer fake.Stop()
	conn, err := grpc.NewClient(fake.Addr(), grpc.WithNoProxy(), grpc.WithTransportCredentials(insecure.NewCredentials()))
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = conn.Close() }()

	h, err := healthpb.NewHealthClient(conn).Check(t.Context(), &healthpb.HealthCheckRequest{})
	if err != nil || h.GetStatus() != healthpb.HealthCheckResponse_SERVING {
		t.Errorf("health: %v, %v", h, err)
	}

	rpc := pb.NewNormalizerServiceClient(conn)
	free, noText := false, "<div>no blocks</div>"
	call := func(req *pb.NormalizeRequest) codes.Code {
		_, err := rpc.Normalize(t.Context(), req)
		return status.Code(err)
	}
	if got := call(&pb.NormalizeRequest{TitleRaw: " "}); got != codes.InvalidArgument {
		t.Errorf("empty title: %v", got)
	}
	if got := call(&pb.NormalizeRequest{TitleRaw: "a", ContentRaw: &noText, IsPremium: &free}); got != codes.FailedPrecondition {
		t.Errorf("free article without text: %v", got)
	}
	fake.SetError(status.Error(codes.Internal, "x"), 1)
	if got := call(&pb.NormalizeRequest{TitleRaw: "a"}); got != codes.Internal {
		t.Errorf("first call: %v", got)
	}
	if got := call(&pb.NormalizeRequest{TitleRaw: "a"}); got != codes.OK {
		t.Errorf("second call: %v", got)
	}
	if fake.Calls() != 4 {
		t.Errorf("calls = %d", fake.Calls())
	}
	if fake.Start() == nil {
		t.Error("a second start must fail")
	}
}
