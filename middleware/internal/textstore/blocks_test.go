package textstore

import (
	"encoding/json"
	"reflect"
	"strings"
	"testing"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

var sample = []news.Block{
	{Type: news.Subheading, Text: "Título <b> & \"aspas\""},
	{Type: news.Paragraph, Text: "Uma linha\ne outra"},
	{Type: news.Quote, Text: ""},
	{Type: news.List, Ordered: true, Items: []string{"um", "<dois>"}},
	{Type: news.List, Items: []string{}},
}

const sampleJSON = `[{"type":"subheading","text":"Título <b> & \"aspas\""},` +
	`{"type":"paragraph","text":"Uma linha\ne outra"},` +
	`{"type":"quote","text":""},` +
	`{"type":"list","ordered":true,"items":["um","<dois>"]},` +
	`{"type":"list","ordered":false,"items":[]}]`

func TestMarshalBlocks(t *testing.T) {
	tests := map[string]struct {
		blocks []news.Block
		want   string
	}{
		"every kind":           {sample, sampleJSON},
		"no blocks":            {nil, `[]`},
		"a list without items": {[]news.Block{{Type: news.List}}, `[{"type":"list","ordered":false,"items":[]}]`},
	}
	for name, tt := range tests {
		t.Run(name, func(t *testing.T) {
			got, err := MarshalBlocks(tt.blocks)
			if err != nil {
				t.Fatal(err)
			}
			if string(got) != tt.want {
				t.Errorf("got  %s\nwant %s", got, tt.want)
			}
		})
	}
}

func TestMarshalBlocksRefusesAnUnknownType(t *testing.T) {
	_, err := MarshalBlocks([]news.Block{{Type: "video", Text: "secret words"}})
	if err == nil || strings.Contains(err.Error(), "secret") {
		t.Errorf("got %v", err)
	}
}

func TestUnmarshalBlocksIsTheReverse(t *testing.T) {
	got, err := UnmarshalBlocks([]byte(sampleJSON))
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(got, sample) {
		t.Errorf("got %+v", got)
	}
}

func TestUnmarshalBlocksRefusesOtherFormats(t *testing.T) {
	for name, in := range map[string]string{
		"not JSON":           `[secret`,
		"nothing":            ``,
		"null":               `null`,
		"an object":          `{"secret":1}`,
		"no type":            `[{"text":"secret"}]`,
		"unknown type":       `[{"type":"secret","text":"secret"}]`,
		"no text":            `[{"type":"paragraph"}]`,
		"text is a number":   `[{"type":"paragraph","text":1}]`,
		"list without items": `[{"type":"list","ordered":true}]`,
		"list with null":     `[{"type":"list","ordered":true,"items":null}]`,
		"list without order": `[{"type":"list","items":["secret"]}]`,
	} {
		t.Run(name, func(t *testing.T) {
			got, err := UnmarshalBlocks([]byte(in))
			if err == nil {
				t.Fatalf("got %+v, want an error", got)
			}
			if strings.Contains(err.Error(), "secret") {
				t.Errorf("the error quotes the text: %v", err)
			}
		})
	}
}

func TestCleanText(t *testing.T) {
	data, err := marshalClean(sample)
	if err != nil {
		t.Fatal(err)
	}
	if want := `{"version":1,"blocks":` + sampleJSON + `}`; string(data) != want {
		t.Errorf("got  %s\nwant %s", data, want)
	}
	if !json.Valid(data) {
		t.Error("not valid JSON")
	}

	for name, in := range map[string]string{
		"not JSON":    `{`,
		"no version":  `{"blocks":[]}`,
		"new version": `{"version":2,"blocks":[]}`,
		"no blocks":   `{"version":1}`,
		"null blocks": `{"version":1,"blocks":null}`,
	} {
		if _, err := unmarshalClean([]byte(in)); err == nil {
			t.Errorf("%s: want an error", name)
		}
	}
}
