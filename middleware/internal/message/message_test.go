package message

import (
	"encoding/json"
	"errors"
	"fmt"
	"maps"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

var now = time.Date(2026, 3, 1, 12, 0, 0, 0, time.UTC)

type fields map[string]any

func validArticle() fields {
	return fields{
		"newspaper":    "A Bola",
		"website":      "abola",
		"url":          "https://www.abola.pt/noticias/exemplo-1?id=2",
		"title_raw":    "Título de exemplo",
		"tags":         []string{"sporting", "benfica"},
		"section":      "Futebol",
		"is_premium":   false,
		"published_at": "2026-03-01T10:30:00+01:00",
		"seen_at":      "2026-03-01T11:00:00Z",
		"content_raw":  "<p>Um texto &amp; mais</p>\n\t<p>Fim</p>",
	}
}

func validCheck() fields {
	return fields{
		"website": "record", "started_at": "2026-03-01T11:00:00Z", "ended_at": "2026-03-01T11:01:00Z",
		"found": 20, "new": 3, "failed": 1, "error": nil,
	}
}

func with(base, change fields) []byte {
	all := maps.Clone(base)
	for k, v := range change {
		if v == missing {
			delete(all, k)
		} else {
			all[k] = v
		}
	}
	body, err := json.Marshal(all)
	if err != nil {
		panic(err)
	}
	return body
}

const missing = "<missing>"

func TestParseArticle(t *testing.T) {
	got, err := ParseArticle(with(validArticle(), fields{"a_new_field": 1}), now)
	if err != nil {
		t.Fatal(err)
	}
	want := news.Raw{
		Newspaper: "A Bola", Website: "abola", URL: "https://www.abola.pt/noticias/exemplo-1?id=2",
		Title: "Título de exemplo", Tags: []string{"benfica", "sporting"},
		Section: new("Futebol"), IsPremium: new(false),
		PublishedAt: new(time.Date(2026, 3, 1, 9, 30, 0, 0, time.UTC)),
		SeenAt:      time.Date(2026, 3, 1, 11, 0, 0, 0, time.UTC),
		Content:     new("<p>Um texto &amp; mais</p>\n\t<p>Fim</p>"),
	}
	if !reflect.DeepEqual(got, want) {
		t.Errorf("got  %+v\nwant %+v", got, want)
	}
}

func TestParseArticleChangesValues(t *testing.T) {
	tests := map[string]struct {
		change fields
		check  func(news.Raw) bool
	}{
		"optional fields are missing": {
			fields{"section": missing, "is_premium": missing, "published_at": missing, "content_raw": missing},
			func(a news.Raw) bool {
				return a.Section == nil && a.IsPremium == nil && a.PublishedAt == nil && a.Content == nil
			},
		},
		"optional fields are null": {
			fields{"section": nil, "is_premium": nil, "published_at": nil, "content_raw": nil},
			func(a news.Raw) bool {
				return a.Section == nil && a.IsPremium == nil && a.PublishedAt == nil && a.Content == nil
			},
		},
		"a premium article loses its text": {
			fields{"is_premium": true},
			func(a news.Raw) bool { return a.Content == nil && *a.IsPremium && a.Title != "" },
		},
		"an article that is maybe premium loses its text": {
			fields{"is_premium": nil},
			func(a news.Raw) bool { return a.Content == nil && a.IsPremium == nil && a.Title != "" },
		},
		"an empty text":                   {fields{"content_raw": ""}, func(a news.Raw) bool { return a.Content == nil }},
		"a blank text":                    {fields{"content_raw": " \n\t\u00a0\x00"}, func(a news.Raw) bool { return a.Content == nil }},
		"a blank section":                 {fields{"section": " \x00"}, func(a news.Raw) bool { return a.Section == nil }},
		"control characters in the text":  {fields{"content_raw": "a\x00b\r\n\tc\u0085\x7fd"}, func(a news.Raw) bool { return *a.Content == "ab\n\tcd" }},
		"control characters in the lines": {fields{"title_raw": " a\x00b\r\n c\td \x1b", "section": "x\ny", "newspaper": " O  Jogo "}, func(a news.Raw) bool { return a.Title == "ab c d" && *a.Section == "x y" && a.Newspaper == "O Jogo" }},
		"half of a character":             {fields{"title_raw": json.RawMessage(`"a\ud800b"`)}, func(a news.Raw) bool { return a.Title == "a\ufffdb" }},
		"repeated tags":                   {fields{"tags": []string{"b", "a", "b"}}, func(a news.Raw) bool { return reflect.DeepEqual(a.Tags, []string{"a", "b"}) }},
		"no tags":                         {fields{"tags": []string{}}, func(a news.Raw) bool { return len(a.Tags) == 0 }},
		"50 tags, and one twice":          {fields{"tags": append(manyTags(50), "club-1")}, func(a news.Raw) bool { return len(a.Tags) == 50 }},
		"seen in the future":              {fields{"seen_at": "2026-03-01T12:00:01Z"}, func(a news.Raw) bool { return a.SeenAt.Equal(now) }},
		"longest title":                   {fields{"title_raw": strings.Repeat("é", 1000)}, func(a news.Raw) bool { return len(a.Title) == 2000 }},
		"longest address":                 {fields{"url": address(2000)}, func(a news.Raw) bool { return len(a.URL) == 2000 }},
		"longest website":                 {fields{"website": strings.Repeat("a", 60)}, func(a news.Raw) bool { return len(a.Website) == 60 }},
	}
	for name, tt := range tests {
		t.Run(name, func(t *testing.T) {
			got, err := ParseArticle(with(validArticle(), tt.change), now)
			if err != nil {
				t.Fatal(err)
			}
			if !tt.check(got) {
				t.Errorf("got %+v", got)
			}
		})
	}
}

func manyTags(n int) []string {
	tags := make([]string, n)
	for i := range tags {
		tags[i] = fmt.Sprintf("club-%d", i)
	}
	return tags
}

func address(length int) string {
	const start = "https://a.pt/"
	return start + strings.Repeat("a", length-len(start))
}

func TestParseArticleRejects(t *testing.T) {
	tests := map[string]fields{
		"no newspaper":                {"newspaper": missing},
		"no website":                  {"website": missing},
		"no url":                      {"url": missing},
		"no title":                    {"title_raw": missing},
		"no tags":                     {"tags": missing},
		"no seen_at":                  {"seen_at": missing},
		"newspaper is null":           {"newspaper": nil},
		"tags is null":                {"tags": nil},
		"blank newspaper":             {"newspaper": " \n"},
		"long newspaper":              {"newspaper": strings.Repeat("a", 101)},
		"blank title":                 {"title_raw": " \x00\u00a0"},
		"long title":                  {"title_raw": strings.Repeat("a", 1001)},
		"title is a number":           {"title_raw": 5},
		"long section":                {"section": strings.Repeat("a", 1001)},
		"premium is text":             {"is_premium": "secret"},
		"empty website":               {"website": ""},
		"website is a path":           {"website": "../secret"},
		"website with capitals":       {"website": "Secret"},
		"website starts with -":       {"website": "-secret"},
		"website with a new line":     {"website": "secret\n"},
		"long website":                {"website": strings.Repeat("a", 61)},
		"tag with a space":            {"tags": []string{"benfica", "secret club"}},
		"tag is null":                 {"tags": []any{nil}},
		"tag is a number":             {"tags": []any{7}},
		"51 tags":                     {"tags": manyTags(51)},
		"http":                        {"url": "http://secret.pt/"},
		"script address":              {"url": "javascript:secret"},
		"relative address":            {"url": "/secret"},
		"no scheme":                   {"url": "//secret.pt/a"},
		"no host":                     {"url": "https:///secret"},
		"broken address":              {"url": "https://secret.pt/%zz"},
		"address with a user":         {"url": "https://secret:secret@a.pt/"},
		"address with a port":         {"url": "https://secret.pt:8443/"},
		"address with the usual port": {"url": "https://secret.pt:443/"},
		"address with an empty port":  {"url": "https://secret.pt:/"},
		"address with a fragment":     {"url": "https://secret.pt/#a"},
		"address, empty fragment":     {"url": "https://secret.pt/#"},
		"address with a space":        {"url": "https://secret.pt/a b"},
		"address with a new line":     {"url": "https://secret.pt/a\n"},
		"long address":                {"url": address(2001)},
		"seen_at is empty":            {"seen_at": ""},
		"seen_at without offset":      {"seen_at": "2026-03-01T11:00:00"},
		"seen_at is a number":         {"seen_at": 1},
		"seen_at before 2000":         {"seen_at": "1999-12-31T23:59:59Z"},
		"published_at is not a time":  {"published_at": "secret"},
		"published_at, no offset":     {"published_at": "2026-03-01T11:00:00"},
		"published_at before 2000":    {"published_at": "2000-01-01T00:30:00+01:00"},
		"published_at after 2100":     {"published_at": "2101-01-01T00:00:00Z"},
		"content is a list":           {"content_raw": []string{"secret"}},
	}
	for name, change := range tests {
		t.Run(name, func(t *testing.T) {
			got, err := ParseArticle(with(validArticle(), change), now)
			rejected(t, err)
			if !reflect.DeepEqual(got, news.Raw{}) {
				t.Errorf("got %+v with the error", got)
			}
		})
	}
}

func rejected(t *testing.T, err error) {
	t.Helper()
	if !errors.Is(err, news.ErrRejected) {
		t.Fatalf("got %v, want a rejected message", err)
	}
	if strings.Contains(strings.ToLower(err.Error()), "secret") {
		t.Errorf("the error quotes the message: %v", err)
	}
}

func TestBrokenMessages(t *testing.T) {
	article := string(with(validArticle(), nil))
	check := string(with(validCheck(), nil))
	padding := func(valid string) string { return valid + strings.Repeat(" ", MaxSize-len(valid)) }
	for name, change := range map[string]func(string) string{
		"empty":         func(string) string { return "" },
		"not JSON":      func(string) string { return "secret" },
		"null":          func(string) string { return "null" },
		"a list":        func(valid string) string { return "[" + valid + "]" },
		"cut":           func(valid string) string { return valid[:len(valid)-1] },
		"trailing data": func(valid string) string { return valid + "{}" },
		"not UTF-8":     func(valid string) string { return strings.Replace(valid, "website", "web\xffsite", 1) },
		"too large":     func(valid string) string { return padding(valid) + " " },
	} {
		t.Run(name, func(t *testing.T) {
			_, err := ParseArticle([]byte(change(article)), now)
			rejected(t, err)
			_, err = ParseCheck([]byte(change(check)))
			rejected(t, err)
		})
	}

	if _, err := ParseArticle([]byte(padding(article)), now); err != nil {
		t.Errorf("an article of the largest size: %v", err)
	}
	if _, err := ParseCheck([]byte(padding(check))); err != nil {
		t.Errorf("a check of the largest size: %v", err)
	}
}

func TestParseCheck(t *testing.T) {
	want := news.Check{
		Website:   "record",
		StartedAt: time.Date(2026, 3, 1, 11, 0, 0, 0, time.UTC),
		EndedAt:   time.Date(2026, 3, 1, 11, 1, 0, 0, time.UTC),
		Found:     20, New: 3, Failed: 1,
	}
	got, err := ParseCheck(with(validCheck(), fields{"a_new_field": 1}))
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Errorf("got %+v, %v", got, err)
	}

	want.Found, want.New, want.Failed = 0, 0, 0
	got, err = ParseCheck(with(validCheck(), fields{"found": missing, "new": missing, "failed": missing, "error": missing}))
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Errorf("without optional fields: got %+v, %v", got, err)
	}
}

func TestParseCheckError(t *testing.T) {
	for name, tt := range map[string]struct{ in, want string }{
		"one line":  {"blocked:\r\n\x00status 403", "blocked: status 403"},
		"long":      {strings.Repeat("é", 501), strings.Repeat("é", 500)},
		"no reason": {" ", "unknown error"},
	} {
		got, err := ParseCheck(with(validCheck(), fields{"error": tt.in}))
		if err != nil || got.Error == nil || *got.Error != tt.want {
			t.Errorf("%s: got %+v, %v", name, got, err)
		}
	}
}

func TestParseCheckRejects(t *testing.T) {
	for name, change := range map[string]fields{
		"no website":       {"website": missing},
		"bad website":      {"website": "a/secret"},
		"no start":         {"started_at": missing},
		"no end":           {"ended_at": missing},
		"start, no offset": {"started_at": "2026-03-01T11:00:00"},
		"end is no time":   {"ended_at": "secret"},
		"old start":        {"started_at": "1999-01-01T00:00:00Z"},
		"end before start": {"ended_at": "2026-03-01T10:59:59Z"},
		"negative found":   {"found": -1},
		"negative new":     {"new": -1},
		"negative failed":  {"failed": -1},
		"huge count":       {"found": 1 << 31},
		"count is a part":  {"new": 1.5},
		"count is text":    {"failed": "secret"},
		"error is a list":  {"error": []string{"secret"}},
	} {
		t.Run(name, func(t *testing.T) {
			_, err := ParseCheck(with(validCheck(), change))
			rejected(t, err)
		})
	}
}
