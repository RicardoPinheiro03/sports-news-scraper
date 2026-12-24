// Package normalizer calls the normalizer (Scala) with gRPC.
package normalizer

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"google.golang.org/grpc"
	"google.golang.org/grpc/backoff"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials/insecure"
	"google.golang.org/grpc/keepalive"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/proto"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	pb "github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizerpb"
)

// maxMessage is the size limit of normalizer.proto.
const maxMessage = 4 << 20

var (
	// ErrUnavailable means that the normalizer can't be reached. The article is fine.
	ErrUnavailable = errors.New("normalizer: not available")
	// ErrPermanent means that the same call will never succeed.
	ErrPermanent = errors.New("normalizer: article refused")
)

// Result is one clean article.
type Result struct {
	Title  string
	Blocks []news.Block
	// LostCharacters is true when a letter was already lost in the raw text.
	LostCharacters bool
}

// Client calls the normalizer. It is safe for use by several goroutines.
type Client struct {
	conn    *grpc.ClientConn
	rpc     pb.NormalizerServiceClient
	timeout time.Duration
}

// New makes a client. It connects at the first call, so a stopped normalizer is not an
// error here. Each call takes at most timeout.
func New(addr string, timeout time.Duration) (*Client, error) {
	retry := backoff.DefaultConfig
	retry.MaxDelay = 10 * time.Second // the default of 2 minutes is long after a restart
	conn, err := grpc.NewClient(addr,
		grpc.WithTransportCredentials(insecure.NewCredentials()),
		grpc.WithNoProxy(), // the normalizer is always in the private network
		grpc.WithConnectParams(grpc.ConnectParams{Backoff: retry, MinConnectTimeout: 5 * time.Second}),
		// This finds a dead connection. A server allows one ping every 5 minutes by default.
		grpc.WithKeepaliveParams(keepalive.ClientParameters{Time: 6 * time.Minute, Timeout: 10 * time.Second}),
		grpc.WithDefaultCallOptions(
			grpc.MaxCallSendMsgSize(maxMessage),
			grpc.MaxCallRecvMsgSize(maxMessage),
		),
	)
	if err != nil {
		return nil, fmt.Errorf("normalizer: bad address: %w", err)
	}
	return &Client{conn: conn, rpc: pb.NewNormalizerServiceClient(conn), timeout: timeout}, nil
}

// Close ends the connection.
func (c *Client) Close() error { return c.conn.Close() }

// Normalize cleans one article. Errors never contain text of the article or of the server.
// When ctx ends, the error is ctx.Err().
func (c *Client) Normalize(ctx context.Context, website, title string, content *string, premium *bool) (Result, error) {
	req := &pb.NormalizeRequest{Website: website, TitleRaw: title, ContentRaw: content, IsPremium: premium}
	if proto.Size(req) > maxMessage {
		return Result{}, fmt.Errorf("%w: over 4 MB", ErrPermanent)
	}
	if !utf8.ValidString(title) || (content != nil && !utf8.ValidString(*content)) {
		return Result{}, fmt.Errorf("%w: not valid UTF-8", ErrPermanent)
	}

	callCtx, cancel := context.WithTimeout(ctx, c.timeout)
	defer cancel()
	resp, err := c.rpc.Normalize(callCtx, req)
	if err != nil {
		if ctx.Err() != nil {
			return Result{}, ctx.Err()
		}
		return Result{}, callError(status.Code(err))
	}
	return readAnswer(resp)
}

func callError(code codes.Code) error {
	switch code {
	case codes.Unavailable:
		return ErrUnavailable
	case codes.InvalidArgument, codes.FailedPrecondition:
		return fmt.Errorf("%w: %s", ErrPermanent, code)
	default:
		return fmt.Errorf("normalizer: call failed: %s", code)
	}
}

// readAnswer checks the answer, because it comes from another program that read
// untrusted HTML.
func readAnswer(resp *pb.NormalizeResponse) (Result, error) {
	title := strings.TrimSpace(resp.GetTitle())
	if title == "" {
		return Result{}, errors.New("normalizer: bad answer: empty title")
	}
	if !validText(title, false) {
		return Result{}, errors.New("normalizer: bad answer: invalid title")
	}
	result := Result{Title: title}
	for _, b := range resp.GetBlocks() {
		block, err := readBlock(b)
		if err != nil {
			return Result{}, err
		}
		if block.Text != "" || len(block.Items) > 0 {
			result.Blocks = append(result.Blocks, block)
		}
	}
	for _, w := range resp.GetWarnings() {
		if w == pb.Warning_WARNING_LOST_CHARACTERS {
			result.LostCharacters = true
		}
	}
	return result, nil
}

func readBlock(b *pb.Block) (news.Block, error) {
	var block news.Block
	var texts []string
	switch kind := b.GetKind().(type) {
	case *pb.Block_Paragraph:
		block.Type, texts = news.Paragraph, []string{kind.Paragraph.GetText()}
	case *pb.Block_Subheading:
		block.Type, texts = news.Subheading, []string{kind.Subheading.GetText()}
	case *pb.Block_Quote:
		block.Type, texts = news.Quote, []string{kind.Quote.GetText()}
	case *pb.Block_List:
		block.Type, block.Ordered, texts = news.List, kind.List.GetOrdered(), kind.List.GetItems()
	default:
		return news.Block{}, errors.New("normalizer: bad answer: unknown block")
	}
	for _, text := range texts {
		if !validText(text, true) {
			return news.Block{}, errors.New("normalizer: bad answer: invalid text")
		}
		if strings.TrimSpace(text) == "" {
			continue
		}
		if block.Type == news.List {
			block.Items = append(block.Items, text)
		} else {
			block.Text = text
		}
	}
	return block, nil
}

// validText refuses control characters. PostgreSQL can't save a NUL, for example.
func validText(s string, lines bool) bool {
	return utf8.ValidString(s) && !strings.ContainsFunc(s, func(r rune) bool {
		return unicode.IsControl(r) && (!lines || (r != '\n' && r != '\t'))
	})
}
