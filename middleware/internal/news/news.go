// Package news has the types that the parts of the middleware share.
package news

import (
	"errors"
	"time"
)

// Backup is the website that shows articles of other newspapers. An address there is
// used only when we have none on the newspaper's own website.
const Backup = "sapo"

// Raw is one article as the scraper read it, already checked.
type Raw struct {
	Newspaper   string
	Website     string
	URL         string // clean address, the "same link" check
	Title       string
	Tags        []string // sorted, no repeats
	Section     *string
	IsPremium   *bool
	PublishedAt *time.Time
	SeenAt      time.Time // never in the future
	Content     *string   // HTML, untrusted. Only for a free article
}

// Check is the report of one check of a website.
type Check struct {
	Website   string
	StartedAt time.Time
	EndedAt   time.Time
	Found     int
	New       int
	Failed    int
	Error     *string
}

// SaveResult says what SaveRaw did.
type SaveResult struct {
	ID int64
	// NeedsCleaning is true for a new or a changed article.
	NeedsCleaning bool
	// Announce is true when an article that users already see got a new club, or lost its old
	// text because the new version is not free or has no text. Redis needs the new state now.
	Announce bool
}

// Job is one article that waits for the normalizer.
type Job struct {
	ArticleID  int64
	Token      int64 // changes when the article changes, so an old answer is not saved
	Website    string
	Title      string
	RawTextKey *string
	IsPremium  *bool
	Attempts   int // counted tries before this one
}

// CompleteResult says what changed for the users after a cleaning.
type CompleteResult struct {
	// Stale is true when the article changed during the cleaning. Nothing was saved.
	Stale bool
	// VisibleID is the article that users now see. It is not Job.ArticleID when the
	// article was the same news as another one.
	VisibleID int64
	// New is true when VisibleID was not visible before.
	New bool
	// Changed is true when VisibleID was visible before and looks different now.
	Changed bool
	// RemovedID is an article that was visible and is gone now, or 0.
	RemovedID int64
}

// Visible is one row of the view visible_articles.
type Visible struct {
	ID           int64
	Newspaper    string
	Title        string
	URL          string
	Website      string
	Section      *string
	IsPremium    *bool
	CleanTextKey *string
	PublishedAt  *time.Time
	FirstSeenAt  time.Time
	UpdatedAt    time.Time
	SortAt       time.Time
	Clubs        []string
}

// BlockType is the kind of one part of an article.
type BlockType string

// The kinds of contracts/storage/clean-text.schema.json.
const (
	Paragraph  BlockType = "paragraph"
	Subheading BlockType = "subheading"
	Quote      BlockType = "quote"
	List       BlockType = "list"
)

// Block is one part of a clean article. Text is for all kinds except List.
type Block struct {
	Type    BlockType
	Text    string
	Ordered bool
	Items   []string
}

// ErrRejected marks data that can never be saved, however often we try.
var ErrRejected = errors.New("rejected")
