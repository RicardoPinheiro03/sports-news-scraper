package store

import (
	"errors"
	"math"
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

func TestSaveRawNewArticle(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	a.Tags = []string{"benfica", "new-club"}
	a.PublishedAt = new(base.Add(1_999_999 * time.Nanosecond))
	a.SeenAt = base.Add(time.Minute + 2_999_999*time.Nanosecond)
	res := save(t, s, a)
	equal(t, "result", res, news.SaveResult{ID: res.ID, NeedsCleaning: true})
	equal(t, "status", status(t, s, res.ID), "raw")
	equal(t, "name of an unknown club", query[string](t, s, `SELECT name FROM clubs WHERE id = 'new-club'`), "new-club")
	if visible(t, s, res.ID) != nil {
		t.Error("an article without a clean title is visible")
	}

	job := claim(t, s)
	equal(t, "job website", job.Website, "abola")
	equal(t, "job title", job.Title, "Raw 1")
	equal(t, "job key", *job.RawTextKey, "abola/raw/1")
	equal(t, "job premium", *job.IsPremium, false)
	equal(t, "job attempts", job.Attempts, 0)

	complete(t, s, *job, "Clean 1")
	v := visible(t, s, res.ID)
	equal(t, "published", *v.PublishedAt, base.Add(time.Millisecond))
	equal(t, "first seen", v.FirstSeenAt, base.Add(time.Minute+2*time.Millisecond))
	equal(t, "updated", v.UpdatedAt, v.FirstSeenAt)
	equal(t, "sort", v.SortAt, *v.PublishedAt)
	equalList(t, "clubs", v.Clubs, []string{"benfica", "new-club"})
}

func TestSaveRawOnlyRequiredFields(t *testing.T) {
	s := newStore(t)
	a := news.Raw{Newspaper: "A Bola", Website: "abola", URL: "https://abola.example/1", Title: "T", SeenAt: base}
	res, err := s.SaveRaw(t.Context(), a, nil)
	must(t, err)
	job := claim(t, s)
	if job.RawTextKey != nil || job.IsPremium != nil {
		t.Errorf("got %v and %v, want nil", job.RawTextKey, job.IsPremium)
	}
	_, err = s.CompleteJob(t.Context(), *job, "T", nil)
	must(t, err)
	v := visible(t, s, res.ID)
	if v.Section != nil || v.IsPremium != nil || v.CleanTextKey != nil || v.PublishedAt != nil || len(v.Clubs) != 0 {
		t.Errorf("got %+v, want empty fields", v)
	}
	equal(t, "sort", v.SortAt, base)
}

func TestSaveRawSameMessageAgain(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	id := saveClean(t, s, a, "Clean").VisibleID
	a.SeenAt = a.SeenAt.Add(time.Hour)
	a.Section, a.PublishedAt = new("other"), nil // not a reason for a new cleaning
	equal(t, "result", save(t, s, a), news.SaveResult{ID: id})
	v := visible(t, s, id)
	equal(t, "section", *v.Section, "futebol")
	equal(t, "updated", v.UpdatedAt, base.Add(time.Minute))
	equal(t, "jobs", count(t, s, "cleaning_jobs"), 0)
}

func TestSaveRawNewClub(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	job := saveAndClaim(t, s, a)
	a.Tags = []string{"porto"}
	equal(t, "not visible yet", save(t, s, a), news.SaveResult{ID: job.ArticleID})
	complete(t, s, job, "Clean")

	a.Tags = []string{"benfica", "sporting"}
	a.SeenAt = base // clubs of an older message count too
	equal(t, "visible", save(t, s, a), news.SaveResult{ID: job.ArticleID, Announce: true})
	equal(t, "again", save(t, s, a), news.SaveResult{ID: job.ArticleID})
	equalList(t, "clubs", visible(t, s, job.ArticleID).Clubs, []string{"benfica", "porto", "sporting"})
}

func TestSaveRawChangedArticle(t *testing.T) {
	changes := map[string]func(*news.Raw) *string{
		"title":   func(a *news.Raw) *string { a.Title = "Raw new"; return new("abola/raw/1") },
		"text":    func(*news.Raw) *string { return new("abola/raw/2") },
		"no text": func(*news.Raw) *string { return nil },
		"premium": func(a *news.Raw) *string { a.IsPremium = new(true); return nil },
		"unknown": func(a *news.Raw) *string { a.IsPremium = nil; return new("abola/raw/1") },
	}
	s := newStore(t)
	for name, change := range changes {
		t.Run(name, func(t *testing.T) {
			a := article("abola", name)
			id := saveClean(t, s, a, "Clean "+name).VisibleID
			key := change(&a)
			a.SeenAt = a.SeenAt.Add(time.Hour)
			a.Section, a.PublishedAt = nil, new(base.Add(time.Second))
			res, err := s.SaveRaw(t.Context(), a, key)
			must(t, err)
			hidden := name == "premium" || name == "unknown"
			equal(t, "result", res, news.SaveResult{ID: id, NeedsCleaning: true, Announce: hidden})
			equal(t, "status", status(t, s, id), "raw")

			v := visible(t, s, id)
			equal(t, "old title", v.Title, "Clean "+name)
			if hidden {
				if v.CleanTextKey != nil {
					t.Errorf("users still see the old text %s", *v.CleanTextKey)
				}
			} else {
				equal(t, "old text", same(v.CleanTextKey, new("abola/clean/1")), true)
			}
			equal(t, "updated", v.UpdatedAt, a.SeenAt)
			equal(t, "first seen", v.FirstSeenAt, base.Add(time.Minute))
			equal(t, "published", *v.PublishedAt, base.Add(time.Second))
			if v.Section != nil {
				t.Error("the section did not change")
			}
			job := claim(t, s)
			equal(t, "job title", job.Title, a.Title)
			equal(t, "job key", same(job.RawTextKey, key), true)
			got := complete(t, s, *job, "New "+name)
			equal(t, "complete", got, news.CompleteResult{VisibleID: id, Changed: true})
			equal(t, "status", status(t, s, id), "clean")
			equal(t, "new title", visible(t, s, id).Title, "New "+name)
		})
	}
}

func TestSaveRawAnnouncesOnlyAVisibleArticle(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	id := save(t, s, a).ID
	a.IsPremium = new(true)
	res, err := s.SaveRaw(t.Context(), a, nil)
	must(t, err)
	equal(t, "result", res, news.SaveResult{ID: id, NeedsCleaning: true})
}

func TestSaveRawKeepsTheTextWhenAnOldMessageIsPremium(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	id := saveClean(t, s, a, "Clean").VisibleID
	a.IsPremium, a.SeenAt = new(true), a.SeenAt.Add(-time.Second)
	res, err := s.SaveRaw(t.Context(), a, nil)
	must(t, err)
	equal(t, "result", res, news.SaveResult{ID: id})
	equal(t, "text", same(visible(t, s, id).CleanTextKey, new("abola/clean/1")), true)
}

func TestSaveRawIgnoresAnOlderVersion(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	id := saveClean(t, s, a, "Clean").VisibleID
	a.Title = "Raw old"
	a.SeenAt = a.SeenAt.Add(-time.Millisecond)
	equal(t, "older", save(t, s, a), news.SaveResult{ID: id})
	a.SeenAt = a.SeenAt.Add(time.Millisecond)
	equal(t, "same time", save(t, s, a), news.SaveResult{ID: id, NeedsCleaning: true})
}

func TestSaveRawBackupDoesNotReplaceTheNewspaper(t *testing.T) {
	s := newStore(t)
	backup := article(news.Backup, "1")
	id := saveClean(t, s, backup, "Same").VisibleID

	backup.Title, backup.SeenAt = "Raw 2", backup.SeenAt.Add(time.Hour)
	equal(t, "only the backup", save(t, s, backup).NeedsCleaning, true)
	complete(t, s, *claim(t, s), "Same")

	own := saveClean(t, s, article("abola", "1"), "Same")
	equal(t, "merged", own.VisibleID, id)
	backup.Title, backup.SeenAt = "Raw 3", backup.SeenAt.Add(time.Hour)
	backup.Tags = []string{"porto"}
	equal(t, "with the newspaper", save(t, s, backup), news.SaveResult{ID: id, Announce: true})
	equal(t, "title", query[string](t, s, `SELECT title_raw FROM articles`), "Raw 1")
}

func TestSaveRawGivesAChangedArticleANewJob(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	old := saveAndClaim(t, s, a)
	must(t, s.RetryJob(t.Context(), old, time.Hour, true, "timeout"))
	must(t, s.RetryJob(t.Context(), old, time.Hour, false, "stopped"))
	a.Title = "Raw 2"
	save(t, s, a)
	job := claim(t, s)
	if job == nil || job.Token == old.Token {
		t.Fatalf("got %v, want a job with a new token", job)
	}
	equal(t, "attempts", job.Attempts, 0)
	equal(t, "clean row", query[bool](t, s, `SELECT deferrals = 0 AND last_error IS NULL FROM cleaning_jobs`), true)
}

func TestSaveRawRejectsBadData(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	a.Title = "bad\x00title"
	if _, err := s.SaveRaw(t.Context(), a, nil); !errors.Is(err, news.ErrRejected) {
		t.Errorf("got %v, want ErrRejected", err)
	}
	a = article("abola", "2")
	a.Tags = []string{"ok", "bad\xff"} // fails after the article is inserted
	if _, err := s.SaveRaw(t.Context(), a, nil); !errors.Is(err, news.ErrRejected) {
		t.Errorf("got %v, want ErrRejected", err)
	}
	equal(t, "articles", count(t, s, "articles"), 0)
	equal(t, "jobs", count(t, s, "cleaning_jobs"), 0)
}

func TestRawTextKey(t *testing.T) {
	s := newStore(t)
	free, premium := article("abola", "free"), article("abola", "premium")
	save(t, s, free)
	_, err := s.SaveRaw(t.Context(), premium, nil)
	must(t, err)

	key, found, err := s.RawTextKey(t.Context(), free.URL)
	must(t, err)
	if !found || key == nil || *key != "abola/raw/1" {
		t.Errorf("free: got %v, %v", key, found)
	}
	key, found, err = s.RawTextKey(t.Context(), premium.URL)
	must(t, err)
	if !found || key != nil {
		t.Errorf("premium: got %v, %v", key, found)
	}
	key, found, err = s.RawTextKey(t.Context(), "https://abola.example/unknown")
	must(t, err)
	if found || key != nil {
		t.Errorf("unknown: got %v, %v", key, found)
	}
}

func TestSaveCheck(t *testing.T) {
	s := newStore(t)
	c := news.Check{Website: "abola", StartedAt: base.Add(1_999_999), EndedAt: base.Add(time.Minute), Found: 9, New: 2, Failed: 1}
	must(t, s.SaveCheck(t.Context(), c))
	must(t, s.SaveCheck(t.Context(), c)) // the same message can arrive twice
	equal(t, "checks", count(t, s, "checks"), 1)
	equal(t, "row", query[bool](t, s, `
		SELECT website = 'abola' AND started_at = $1 AND found = 9 AND new = 2 AND failed = 1 AND error IS NULL
		FROM checks`, base.Add(time.Millisecond)), true)

	c.StartedAt, c.EndedAt, c.Error = base.Add(time.Hour), base.Add(2*time.Hour), new("blocked")
	must(t, s.SaveCheck(t.Context(), c))
	equal(t, "last check", query[time.Time](t, s, `SELECT last_check_at FROM website_status`), base.Add(2*time.Hour))
	equal(t, "last success", query[time.Time](t, s, `SELECT last_success_at FROM website_status`), base.Add(time.Minute))
}

func TestSaveCheckRejectsBadData(t *testing.T) {
	s := newStore(t)
	c := news.Check{Website: "abola", StartedAt: base, EndedAt: base, Found: math.MaxInt32 + 1}
	if err := s.SaveCheck(t.Context(), c); !errors.Is(err, news.ErrRejected) {
		t.Errorf("too large: got %v, want ErrRejected", err)
	}
	c.Found, c.Error = 0, new("bad\x00text")
	if err := s.SaveCheck(t.Context(), c); !errors.Is(err, news.ErrRejected) {
		t.Errorf("bad text: got %v, want ErrRejected", err)
	}
}

func TestSaveRawKeepsTheTextOfAFreeArticleThatComesWithoutText(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	id := saveClean(t, s, a, "Clean").VisibleID
	a.SeenAt = a.SeenAt.Add(time.Hour)
	res, err := s.SaveRaw(t.Context(), a, nil)
	must(t, err)
	equal(t, "result", res, news.SaveResult{ID: id, NeedsCleaning: true})
	// The cleaner refuses a free article without text, and users keep the old one.
	must(t, s.FailJob(t.Context(), *claim(t, s), "no text"))
	equal(t, "text", same(visible(t, s, id).CleanTextKey, new("abola/clean/1")), true)
}
