// Package ingest saves the messages of the scrapers: first the text, then the row.
package ingest

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/message"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/queue"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/textstore"
)

// TextStore keeps the article text.
type TextStore interface {
	PutRaw(ctx context.Context, website, content string) (key string, err error)
}

// Database keeps the articles and the check reports.
type Database interface {
	// RawTextKey gives the key of the text that this address has now. found is false for a new address.
	RawTextKey(ctx context.Context, url string) (key *string, found bool, err error)
	SaveRaw(ctx context.Context, a news.Raw, rawKey *string) (news.SaveResult, error)
	SaveCheck(ctx context.Context, c news.Check) error
}

// Announcer tells the users about a visible article that changed without a cleaning: it has a
// new club, or it became premium and lost its text. It is best effort: it logs its own
// errors, and they never fail the message.
type Announcer interface {
	ClubsChanged(ctx context.Context, id int64)
	// Refill asks for a repair, when it is not known what was saved. It never blocks.
	Refill()
}

// Ingest has the handlers for the two queues. A returned error means that the message is not
// saved. It wraps news.ErrRejected when another try can't help.
type Ingest struct {
	db          Database
	texts       TextStore
	announcer   Announcer
	wakeCleaner func()
	now         func() time.Time
	log         *slog.Logger
}

// New joins the parts. wakeCleaner must return at once.
func New(db Database, texts TextStore, a Announcer, wakeCleaner func(), now func() time.Time, log *slog.Logger) *Ingest {
	return &Ingest{db: db, texts: texts, announcer: a, wakeCleaner: wakeCleaner, now: now, log: log}
}

// Article saves one article message.
func (i *Ingest) Article(ctx context.Context, m queue.Message) error {
	a, err := message.ParseArticle(m.Body, i.now())
	if err != nil {
		return err
	}
	// The text comes first, so that a row never points to a missing text.
	key, err := i.saveText(ctx, a)
	if err != nil {
		return err
	}
	saved, err := i.db.SaveRaw(ctx, a, key)
	if err != nil {
		// Perhaps the database saved it and only its answer was lost. Then the next try finds
		// nothing new to announce.
		i.announcer.Refill()
		return err
	}
	i.log.Info("article saved", "id", saved.ID, "website", a.Website,
		"needs_cleaning", saved.NeedsCleaning, "announce", saved.Announce)
	if saved.NeedsCleaning {
		i.wakeCleaner()
	}
	if saved.Announce {
		i.announcer.ClubsChanged(ctx, saved.ID)
	}
	return nil
}

func (i *Ingest) saveText(ctx context.Context, a news.Raw) (*string, error) {
	if a.Content == nil {
		return nil, nil
	}
	old, found, err := i.db.RawTextKey(ctx, a.URL)
	if err != nil {
		return nil, err
	}
	key := textstore.RawKey(a.Website, *a.Content)
	if found && old != nil && *old == key {
		return &key, nil // the row points to this text, so it is in the storage
	}
	key, err = i.texts.PutRaw(ctx, a.Website, *a.Content)
	if errors.Is(err, textstore.ErrTooLarge) {
		return nil, fmt.Errorf("%w: %w", news.ErrRejected, err)
	}
	if err != nil {
		return nil, err
	}
	return &key, nil
}

// Check saves one check report.
func (i *Ingest) Check(ctx context.Context, m queue.Message) error {
	c, err := message.ParseCheck(m.Body)
	if err != nil {
		return err
	}
	if err := i.db.SaveCheck(ctx, c); err != nil {
		return err
	}
	if c.Error != nil {
		i.log.Warn("the check of a website failed", "website", c.Website, "error", *c.Error)
	}
	return nil
}
