package normalizer_test

import (
	"context"
	"errors"
	"reflect"
	"strings"
	"testing"
	"time"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/fakenormalizer"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizer"
	pb "github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizerpb"
)

func setup(t *testing.T, timeout time.Duration) (*fakenormalizer.Server, *normalizer.Client) {
	t.Helper()
	fake, err := fakenormalizer.New()
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(fake.Stop)
	client, err := normalizer.New(fake.Addr(), timeout)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = client.Close() })
	return fake, client
}

func TestNormalize(t *testing.T) {
	fake, client := setup(t, 10*time.Second)
	html := "<p>One &amp; two</p><h2>Part</h2><blockquote><p>Said</p></blockquote><ol><li>a</li><li>b</li></ol><ul><li>c</li></ul>"
	free := false
	got, err := client.Normalize(t.Context(), "abola", "  A title ", &html, &free)
	if err != nil {
		t.Fatal(err)
	}
	want := normalizer.Result{Title: "A title", Blocks: []news.Block{
		{Type: news.Paragraph, Text: "One & two"},
		{Type: news.Subheading, Text: "Part"},
		{Type: news.Quote, Text: "Said"},
		{Type: news.List, Ordered: true, Items: []string{"a", "b"}},
		{Type: news.List, Items: []string{"c"}},
	}}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got %+v, want %+v", got, want)
	}
	req := fake.LastRequest()
	if req.GetWebsite() != "abola" || req.GetTitleRaw() != "  A title " || req.GetContentRaw() != html || req.IsPremium == nil || *req.IsPremium {
		t.Errorf("wrong request: %v", req)
	}
}

func TestNormalizeWithoutText(t *testing.T) {
	fake, client := setup(t, 10*time.Second)
	got, err := client.Normalize(t.Context(), "abola", "A title", nil, nil)
	if err != nil || got.Title != "A title" || got.Blocks != nil {
		t.Errorf("got %+v, %v", got, err)
	}
	if req := fake.LastRequest(); req.ContentRaw != nil || req.IsPremium != nil {
		t.Errorf("unknown values must stay unset: %v", req)
	}
}

func TestErrorCodes(t *testing.T) {
	fake, client := setup(t, 10*time.Second)
	tests := []struct {
		code codes.Code
		want error // nil for a plain error
	}{
		{codes.InvalidArgument, normalizer.ErrPermanent},
		{codes.FailedPrecondition, normalizer.ErrPermanent},
		{codes.Unavailable, normalizer.ErrUnavailable},
		{codes.Internal, nil},
		{codes.Unknown, nil},
		{codes.DeadlineExceeded, nil},
		{codes.Canceled, nil},
		{codes.ResourceExhausted, nil}, // the server is busy, our request was small
	}
	for _, tt := range tests {
		t.Run(tt.code.String(), func(t *testing.T) {
			fake.SetError(status.Error(tt.code, "SECRET article text"), 1)
			_, err := client.Normalize(t.Context(), "abola", "A title", nil, nil)
			if err == nil {
				t.Fatal("no error")
			}
			for _, kind := range []error{normalizer.ErrPermanent, normalizer.ErrUnavailable} {
				if errors.Is(err, kind) != errors.Is(tt.want, kind) {
					t.Errorf("errors.Is(%v, %v) is wrong", err, kind)
				}
			}
			if errors.Is(err, context.Canceled) || errors.Is(err, context.DeadlineExceeded) {
				t.Errorf("%v looks like our own cancel", err)
			}
			if strings.Contains(err.Error(), "SECRET") {
				t.Errorf("the error has the message of the server: %v", err)
			}
		})
	}
}

func TestSlowNormalizer(t *testing.T) {
	fake, client := setup(t, 50*time.Millisecond)
	fake.SetDelay(time.Minute)
	_, err := client.Normalize(t.Context(), "abola", "A title", nil, nil)
	if err == nil || errors.Is(err, normalizer.ErrUnavailable) || errors.Is(err, normalizer.ErrPermanent) || errors.Is(err, context.DeadlineExceeded) {
		t.Errorf("got %v, want a plain error", err)
	}
}

func TestOwnCancel(t *testing.T) {
	fake, client := setup(t, time.Minute)
	fake.SetDelay(time.Minute)
	ctx, cancel := context.WithCancel(t.Context())
	go func() {
		for fake.Calls() == 0 {
			time.Sleep(time.Millisecond)
		}
		cancel()
	}()
	if _, err := client.Normalize(ctx, "abola", "A title", nil, nil); err != context.Canceled { //nolint:errorlint // exactly ctx.Err()
		t.Errorf("got %v, want context.Canceled", err)
	}
}

func TestStoppedNormalizerComesBack(t *testing.T) {
	fake, client := setup(t, 10*time.Second)
	fake.Stop()
	if _, err := client.Normalize(t.Context(), "abola", "A title", nil, nil); !errors.Is(err, normalizer.ErrUnavailable) {
		t.Fatalf("got %v, want ErrUnavailable", err)
	}
	if err := fake.Start(); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(20 * time.Second)
	for {
		_, err := client.Normalize(t.Context(), "abola", "A title", nil, nil)
		if err == nil {
			return
		}
		if time.Now().After(deadline) {
			t.Fatalf("no connection after the restart: %v", err)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

func TestStopDuringCall(t *testing.T) {
	fake, client := setup(t, time.Minute)
	fake.SetDelay(time.Minute)
	go func() {
		for fake.Calls() == 0 {
			time.Sleep(time.Millisecond)
		}
		fake.Stop()
	}()
	_, err := client.Normalize(t.Context(), "abola", "A title", nil, nil)
	if err == nil || errors.Is(err, normalizer.ErrPermanent) || errors.Is(err, context.Canceled) {
		t.Errorf("got %v, want an error to retry", err)
	}
}

func TestRequestThatCanNeverWork(t *testing.T) {
	fake, client := setup(t, 10*time.Second)
	big := strings.Repeat("x", 4<<20)
	broken := "a\xff"
	for name, content := range map[string]*string{"over 4 MB": &big, "not UTF-8": &broken} {
		if _, err := client.Normalize(t.Context(), "abola", "A title", content, nil); !errors.Is(err, normalizer.ErrPermanent) {
			t.Errorf("%s: got %v, want ErrPermanent", name, err)
		}
	}
	if fake.Calls() != 0 {
		t.Error("the request was sent")
	}
}

func paragraph(text string) *pb.Block {
	return &pb.Block{Kind: &pb.Block_Paragraph{Paragraph: &pb.Paragraph{Text: text}}}
}

func TestBadAnswer(t *testing.T) {
	fake, client := setup(t, 10*time.Second)
	for name, answer := range map[string]*pb.NormalizeResponse{
		"empty title":        {Title: " "},
		"NUL in title":       {Title: "a\x00b"},
		"line in title":      {Title: "a\nb"},
		"unknown block":      {Title: "a", Blocks: []*pb.Block{{}}},
		"NUL in paragraph":   {Title: "a", Blocks: []*pb.Block{paragraph("a\x00b")}},
		"escape in list":     {Title: "a", Blocks: []*pb.Block{{Kind: &pb.Block_List{List: &pb.List{Items: []string{"\x1b"}}}}}},
		"answer over 4 MB":   {Title: "a", Blocks: []*pb.Block{paragraph(strings.Repeat("x", 4<<20))}},
		"text is not UTF-8.": {Title: "a\xff"},
	} {
		t.Run(name, func(t *testing.T) {
			fake.SetAnswer(answer)
			_, err := client.Normalize(t.Context(), "abola", "A title", nil, nil)
			if err == nil || errors.Is(err, normalizer.ErrPermanent) || errors.Is(err, normalizer.ErrUnavailable) {
				t.Errorf("got %v, want a plain error", err)
			}
		})
	}
}

func TestAnswerWithEmptyParts(t *testing.T) {
	fake, client := setup(t, 10*time.Second)
	fake.SetAnswer(&pb.NormalizeResponse{
		Title: "a",
		Blocks: []*pb.Block{
			paragraph(" "), paragraph("text\nline"),
			{Kind: &pb.Block_List{List: &pb.List{Items: []string{"", "b"}}}},
			{Kind: &pb.Block_List{List: &pb.List{}}},
		},
		Warnings: []pb.Warning{99, pb.Warning_WARNING_LOST_CHARACTERS},
	})
	got, err := client.Normalize(t.Context(), "abola", "A title", nil, nil)
	want := normalizer.Result{Title: "a", LostCharacters: true, Blocks: []news.Block{
		{Type: news.Paragraph, Text: "text\nline"}, {Type: news.List, Items: []string{"b"}},
	}}
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Errorf("got %+v, %v, want %+v", got, err, want)
	}
}

func TestBadAddress(t *testing.T) {
	if _, err := normalizer.New("bad\x7f://%", time.Second); err == nil {
		t.Error("no error")
	}
}
