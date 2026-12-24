// Package message turns the bytes from RabbitMQ into checked data. The format is in
// contracts/README.md. All text in a message is untrusted.
package message

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"regexp"
	"slices"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// MaxSize is the largest message, in bytes. The normalizer takes no more than this either.
const MaxSize = 4 << 20

const (
	maxNewspaper = 100  // characters. It is in an index, and a very long value does not fit there
	maxLine      = 1000 // characters
	maxURL       = 2000 // bytes. It is in an index too
	maxTags      = 50
	maxError     = 500 // characters

	firstYear = 2000
	lastYear  = 2100
)

// A website is a folder in the article storage, so its name must be safe there.
var idPattern = regexp.MustCompile(`^[a-z0-9][a-z0-9-]{0,59}$`)

// Pointers show if a required field is missing. Times are strings, because the error of
// time.Time quotes the value.
type article struct {
	Newspaper   *string   `json:"newspaper"`
	Website     *string   `json:"website"`
	URL         *string   `json:"url"`
	TitleRaw    *string   `json:"title_raw"`
	Tags        *[]string `json:"tags"`
	Section     *string   `json:"section"`
	IsPremium   *bool     `json:"is_premium"`
	PublishedAt *string   `json:"published_at"`
	SeenAt      *string   `json:"seen_at"`
	ContentRaw  *string   `json:"content_raw"`
}

type check struct {
	Website   *string `json:"website"`
	StartedAt *string `json:"started_at"`
	EndedAt   *string `json:"ended_at"`
	Found     int32   `json:"found"` // 32 bits, like the column in the database
	New       int32   `json:"new"`
	Failed    int32   `json:"failed"`
	Error     *string `json:"error"`
}

// ParseArticle checks one article message. An error always wraps news.ErrRejected, and it
// names the field but never quotes its value.
func ParseArticle(body []byte, now time.Time) (news.Raw, error) {
	var in article
	if err := decode(body, &in); err != nil {
		return news.Raw{}, err
	}
	var c checker
	a := news.Raw{
		Newspaper: c.line("newspaper", in.Newspaper, maxNewspaper),
		Website:   c.id("website", in.Website),
		URL:       c.url("url", in.URL),
		Title:     c.line("title_raw", in.TitleRaw, maxLine),
		Tags:      c.tags("tags", in.Tags),
		IsPremium: in.IsPremium,
		SeenAt:    c.time("seen_at", in.SeenAt),
	}
	if in.Section != nil && oneLine(*in.Section) != "" {
		a.Section = new(c.line("section", in.Section, maxLine))
	}
	if in.PublishedAt != nil {
		a.PublishedAt = new(c.time("published_at", in.PublishedAt))
	}
	if a.SeenAt.After(now) {
		a.SeenAt = now.UTC()
	}
	// The text of a premium article must never be stored, and neither must a text when the
	// website does not say that it is free.
	if in.ContentRaw != nil && in.IsPremium != nil && !*in.IsPremium {
		if text := withoutControls(*in.ContentRaw); strings.TrimSpace(text) != "" {
			a.Content = &text
		}
	}
	if c.err != nil {
		return news.Raw{}, c.err
	}
	return a, nil
}

// ParseCheck checks one check report. Its errors are like those of ParseArticle.
func ParseCheck(body []byte) (news.Check, error) {
	var in check
	if err := decode(body, &in); err != nil {
		return news.Check{}, err
	}
	var c checker
	out := news.Check{
		Website:   c.id("website", in.Website),
		StartedAt: c.time("started_at", in.StartedAt),
		EndedAt:   c.time("ended_at", in.EndedAt),
		Found:     c.count("found", in.Found),
		New:       c.count("new", in.New),
		Failed:    c.count("failed", in.Failed),
	}
	if out.EndedAt.Before(out.StartedAt) {
		c.fail("ended_at is before started_at")
	}
	if in.Error != nil {
		// The check failed, also when the scraper gives no reason.
		text := cut(oneLine(*in.Error), maxError)
		if text == "" {
			text = "unknown error"
		}
		out.Error = &text
	}
	if c.err != nil {
		return news.Check{}, c.err
	}
	return out, nil
}

func reject(format string, args ...any) error {
	return fmt.Errorf("%w: %s", news.ErrRejected, fmt.Sprintf(format, args...))
}

func decode(body []byte, into any) error {
	if len(body) > MaxSize {
		return reject("the message has %d bytes, more than %d", len(body), MaxSize)
	}
	if !utf8.Valid(body) {
		return reject("the message is not UTF-8")
	}
	err := json.Unmarshal(body, into)
	if wrong, ok := errors.AsType[*json.UnmarshalTypeError](err); ok && wrong.Field != "" {
		return reject("%s has the wrong type", wrong.Field)
	}
	if err != nil {
		return reject("the message is not a JSON object")
	}
	return nil
}

// checker keeps the first problem, so that each field is one line above.
type checker struct{ err error }

func (c *checker) fail(format string, args ...any) {
	if c.err == nil {
		c.err = reject(format, args...)
	}
}

func (c *checker) required(field string, value *string) string {
	if value == nil {
		c.fail("%s is missing", field)
		return ""
	}
	return *value
}

func (c *checker) line(field string, value *string, limit int) string {
	text := oneLine(c.required(field, value))
	if text == "" {
		c.fail("%s is empty", field)
	}
	if n := utf8.RuneCountInString(text); n > limit {
		c.fail("%s has %d characters, more than %d", field, n, limit)
	}
	return text
}

func (c *checker) id(field string, value *string) string {
	id := c.required(field, value)
	if !idPattern.MatchString(id) {
		c.fail("%s is not a valid name", field)
	}
	return id
}

func (c *checker) tags(field string, values *[]string) []string {
	if values == nil {
		c.fail("%s is missing", field)
		return nil
	}
	tags := slices.Clone(*values)
	for _, tag := range tags {
		if !idPattern.MatchString(tag) {
			c.fail("%s has a value that is not a valid name", field)
		}
	}
	slices.Sort(tags)
	tags = slices.Compact(tags)
	if len(tags) > maxTags {
		c.fail("%s has %d values, more than %d", field, len(tags), maxTags)
	}
	return tags
}

func (c *checker) url(field string, value *string) string {
	address := c.required(field, value)
	if len(address) > maxURL {
		c.fail("%s is longer than %d", field, maxURL)
		return ""
	}
	u, err := url.Parse(address)
	switch {
	case err != nil || strings.ContainsFunc(address, notInURL):
		c.fail("%s is not a valid address", field)
	case !strings.HasPrefix(address, "https://") || u.Hostname() == "":
		c.fail("%s is not a complete https address", field)
	case u.User != nil:
		c.fail("%s has a user", field)
	case strings.Contains(u.Host, ":"):
		c.fail("%s has a port", field)
	case strings.Contains(address, "#"):
		c.fail("%s has a fragment", field)
	}
	return address
}

func (c *checker) time(field string, value *string) time.Time {
	text := c.required(field, value)
	t, err := time.Parse(time.RFC3339, text) // needs an offset
	if err != nil {
		c.fail("%s is not a time with an offset", field)
		return time.Time{}
	}
	t = t.UTC()
	if t.Year() < firstYear || t.Year() > lastYear {
		c.fail("%s is not between the years %d and %d", field, firstYear, lastYear)
	}
	return t
}

func (c *checker) count(field string, n int32) int {
	if n < 0 {
		c.fail("%s is negative", field)
	}
	return int(n)
}

func notInURL(r rune) bool { return unicode.IsSpace(r) || unicode.IsControl(r) }

// withoutControls removes control characters, but keeps the lines and tabs of a text.
func withoutControls(text string) string {
	return strings.Map(func(r rune) rune {
		if unicode.IsControl(r) && r != '\n' && r != '\t' {
			return -1
		}
		return r
	}, text)
}

func oneLine(text string) string {
	text = strings.Map(func(r rune) rune {
		switch {
		case unicode.IsSpace(r):
			return ' '
		case unicode.IsControl(r):
			return -1
		}
		return r
	}, text)
	return strings.Join(strings.Fields(text), " ")
}

func cut(text string, limit int) string {
	if runes := []rune(text); len(runes) > limit {
		return string(runes[:limit])
	}
	return text
}
