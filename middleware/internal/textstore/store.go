// Package textstore keeps the article text in an S3 storage. The format of the keys and the
// objects is in contracts/storage.
package textstore

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/url"
	"regexp"
	"strings"
	"time"

	"github.com/aws/aws-sdk-go-v2/aws"
	awshttp "github.com/aws/aws-sdk-go-v2/aws/transport/http"
	"github.com/aws/aws-sdk-go-v2/credentials"
	"github.com/aws/aws-sdk-go-v2/service/s3"
	"github.com/aws/aws-sdk-go-v2/service/s3/types"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

const (
	requestTimeout = 10 * time.Second
	maxAttempts    = 3
	maxObjectSize  = 8 << 20

	rawKind   = "raw"
	cleanKind = "clean"
)

// ErrNotFound means that the storage has no object with this key.
var ErrNotFound = errors.New("the text is not in the storage")

// ErrCorrupt means that the object is there, but it is not a text that this package saved. A
// new try will not help.
var ErrCorrupt = errors.New("the text in the storage is broken")

// ErrTooLarge means that the text is over the size limit, so it was not saved. A new try will
// not help.
var ErrTooLarge = errors.New("the text is too large")

var keyPattern = regexp.MustCompile(`^[a-z0-9][a-z0-9-]*/(raw|clean)/([0-9a-f]{64})$`)

// Config is the address of the storage and the sign-in for it.
type Config struct{ Endpoint, Region, Bucket, AccessKey, SecretKey string }

// Store reads and writes the article text.
type Store struct {
	client *s3.Client
	bucket string
}

// New makes no request, so a stopped storage is not an error here.
func New(cfg Config) (*Store, error) { return newStore(cfg, requestTimeout) }

func newStore(cfg Config, timeout time.Duration) (*Store, error) {
	// The errors say only the name of the setting, because an address can contain a password.
	u, err := url.Parse(cfg.Endpoint)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		return nil, errors.New("the storage endpoint is not a valid http address")
	}
	if cfg.Region == "" || cfg.Bucket == "" || cfg.AccessKey == "" || cfg.SecretKey == "" {
		return nil, errors.New("the storage needs a region, a bucket, an access key and a secret key")
	}
	client := s3.New(s3.Options{
		BaseEndpoint: &cfg.Endpoint,
		Region:       cfg.Region,
		UsePathStyle: true,
		Credentials:  credentials.NewStaticCredentialsProvider(cfg.AccessKey, cfg.SecretKey, ""),
		// The time limit is for one attempt, with its answer.
		HTTPClient:       awshttp.NewBuildableClient().WithTimeout(timeout),
		RetryMaxAttempts: maxAttempts,
		// Not every S3 storage knows the newer checksums. We check our own hash.
		RequestChecksumCalculation: aws.RequestChecksumCalculationWhenRequired,
		ResponseChecksumValidation: aws.ResponseChecksumValidationWhenRequired,
	})
	return &Store{client: client, bucket: cfg.Bucket}, nil
}

// RawKey is the key of a raw text. The same text on the same website has the same key.
func RawKey(website, content string) string { return key(website, rawKind, []byte(content)) }

// PutRaw saves the HTML from the scraper. Saving the same text again changes nothing. A text
// over the size limit gives ErrTooLarge.
func (s *Store) PutRaw(ctx context.Context, website, content string) (string, error) {
	return s.put(ctx, website, rawKind, "text/plain; charset=utf-8", []byte(content))
}

// GetRaw reads a text that PutRaw saved.
func (s *Store) GetRaw(ctx context.Context, key string) (string, error) {
	data, err := s.get(ctx, key, rawKind)
	return string(data), err
}

// PutClean saves the clean text of an article. A text over the size limit gives ErrTooLarge.
func (s *Store) PutClean(ctx context.Context, website string, blocks []news.Block) (string, error) {
	data, err := marshalClean(blocks)
	if err != nil {
		return "", err
	}
	return s.put(ctx, website, cleanKind, "application/json", data)
}

// GetClean reads a text that PutClean saved.
func (s *Store) GetClean(ctx context.Context, key string) ([]news.Block, error) {
	data, err := s.get(ctx, key, cleanKind)
	if err != nil {
		return nil, err
	}
	blocks, err := unmarshalClean(data)
	if err != nil {
		return nil, fmt.Errorf("read %s: %w: %w", key, ErrCorrupt, err)
	}
	return blocks, nil
}

func key(website, kind string, data []byte) string {
	sum := sha256.Sum256(data)
	return website + "/" + kind + "/" + hex.EncodeToString(sum[:])
}

func (s *Store) put(ctx context.Context, website, kind, contentType string, data []byte) (string, error) {
	k := key(website, kind, data)
	if !keyPattern.MatchString(k) {
		return "", errors.New("the website name can't be a folder")
	}
	if len(data) > maxObjectSize {
		return "", fmt.Errorf("%w: %d bytes, more than %d", ErrTooLarge, len(data), maxObjectSize)
	}
	_, err := s.client.PutObject(ctx, &s3.PutObjectInput{
		Bucket: &s.bucket, Key: &k, ContentType: &contentType, Body: bytes.NewReader(data),
	})
	if err != nil {
		return "", fmt.Errorf("save %s: %w", k, err)
	}
	return k, nil
}

func (s *Store) get(ctx context.Context, k, kind string) ([]byte, error) {
	parts := keyPattern.FindStringSubmatch(k)
	if parts == nil || parts[1] != kind {
		return nil, fmt.Errorf("this is not the key of a %s text", kind)
	}
	out, err := s.client.GetObject(ctx, &s3.GetObjectInput{Bucket: &s.bucket, Key: &k})
	if _, missing := errors.AsType[*types.NoSuchKey](err); missing {
		return nil, fmt.Errorf("read %s: %w", k, ErrNotFound)
	}
	if err != nil {
		return nil, fmt.Errorf("read %s: %w", k, err)
	}
	defer func() { _ = out.Body.Close() }()
	data, err := io.ReadAll(io.LimitReader(out.Body, maxObjectSize+1))
	if err != nil {
		return nil, fmt.Errorf("read %s: %w", k, err)
	}
	if len(data) > maxObjectSize {
		return nil, fmt.Errorf("read %s: %w: more than %d bytes", k, ErrCorrupt, maxObjectSize)
	}
	if !strings.HasSuffix(key("", kind, data), parts[2]) {
		return nil, fmt.Errorf("read %s: %w: it does not have the hash of its key", k, ErrCorrupt)
	}
	return data, nil
}
