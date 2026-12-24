package textstore

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// The formats of contracts/storage/clean-text.schema.json.
type (
	cleanText struct {
		Version int             `json:"version"`
		Blocks  json.RawMessage `json:"blocks"`
	}
	textBlock struct {
		Type news.BlockType `json:"type"`
		Text string         `json:"text"`
	}
	listBlock struct {
		Type    news.BlockType `json:"type"`
		Ordered bool           `json:"ordered"`
		Items   []string       `json:"items"`
	}
	anyBlock struct {
		Type    news.BlockType `json:"type"`
		Text    *string        `json:"text"`
		Ordered *bool          `json:"ordered"`
		Items   *[]string      `json:"items"`
	}
)

const cleanVersion = 1

// MarshalBlocks writes the list "blocks" of the clean text. No blocks give an empty list,
// never null.
func MarshalBlocks(blocks []news.Block) (json.RawMessage, error) {
	out := make([]any, 0, len(blocks))
	for i, b := range blocks {
		switch b.Type {
		case news.Paragraph, news.Subheading, news.Quote:
			out = append(out, textBlock{b.Type, b.Text})
		case news.List:
			items := b.Items
			if items == nil {
				items = []string{}
			}
			out = append(out, listBlock{b.Type, b.Ordered, items})
		default:
			return nil, fmt.Errorf("block %d has an unknown type", i)
		}
	}
	return marshal(out)
}

// UnmarshalBlocks is the reverse of MarshalBlocks. Its errors never quote the text.
func UnmarshalBlocks(data []byte) ([]news.Block, error) {
	var in []anyBlock
	if err := json.Unmarshal(data, &in); err != nil {
		return nil, errors.New("the blocks are not valid JSON")
	}
	if in == nil {
		return nil, errors.New("the blocks are null")
	}
	blocks := make([]news.Block, 0, len(in))
	for i, b := range in {
		switch b.Type {
		case news.Paragraph, news.Subheading, news.Quote:
			if b.Text == nil {
				return nil, fmt.Errorf("block %d has no text", i)
			}
			blocks = append(blocks, news.Block{Type: b.Type, Text: *b.Text})
		case news.List:
			if b.Ordered == nil || b.Items == nil {
				return nil, fmt.Errorf("block %d is a list without its fields", i)
			}
			blocks = append(blocks, news.Block{Type: b.Type, Ordered: *b.Ordered, Items: *b.Items})
		default:
			return nil, fmt.Errorf("block %d has an unknown type", i)
		}
	}
	return blocks, nil
}

func marshalClean(blocks []news.Block) ([]byte, error) {
	list, err := MarshalBlocks(blocks)
	if err != nil {
		return nil, err
	}
	return marshal(cleanText{cleanVersion, list})
}

func unmarshalClean(data []byte) ([]news.Block, error) {
	var in cleanText
	if err := json.Unmarshal(data, &in); err != nil {
		return nil, errors.New("the clean text is not valid JSON")
	}
	if in.Version != cleanVersion {
		return nil, fmt.Errorf("the clean text has version %d, not %d", in.Version, cleanVersion)
	}
	return UnmarshalBlocks(in.Blocks)
}

// marshal is json.Marshal that keeps <, > and & as they are.
func marshal(v any) ([]byte, error) {
	var buf bytes.Buffer
	enc := json.NewEncoder(&buf)
	enc.SetEscapeHTML(false)
	if err := enc.Encode(v); err != nil {
		return nil, err
	}
	return bytes.TrimSuffix(buf.Bytes(), []byte("\n")), nil
}
