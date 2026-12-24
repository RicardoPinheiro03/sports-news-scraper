package store

import (
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

func TestCompleteNewArticle(t *testing.T) {
	s := newStore(t)
	job := saveAndClaim(t, s, article("abola", "1"))
	equal(t, "result", complete(t, s, job, "Título"), news.CompleteResult{VisibleID: job.ArticleID, New: true})
	v := visible(t, s, job.ArticleID)
	equal(t, "title", v.Title, "Título")
	equal(t, "text", *v.CleanTextKey, "abola/clean/1")
	equal(t, "status", status(t, s, job.ArticleID), "clean")
	equal(t, "jobs", count(t, s, "cleaning_jobs"), 0)
}

func TestNewspaperArticleJoinsTheBackupArticle(t *testing.T) {
	s := newStore(t)
	backup := article(news.Backup, "1")
	backup.Tags = []string{"porto"}
	id := saveClean(t, s, backup, "Golo de Vitória!").VisibleID
	// The backup article also waits for a cleaning, which is not necessary after the join.
	backup.Title = "Raw changed"
	pending := saveAndClaim(t, s, backup)

	own := article("abola", "2")
	own.Section, own.IsPremium = new("liga"), new(true)
	own.PublishedAt = new(base.Add(-time.Hour))
	own.SeenAt = base // before the backup
	res := saveClean(t, s, own, "golo de VITORIA")
	equal(t, "result", res, news.CompleteResult{VisibleID: id, Changed: true})

	v := visible(t, s, id)
	equal(t, "title", v.Title, "golo de VITORIA")
	equal(t, "url", v.URL, own.URL)
	equal(t, "website", v.Website, "abola")
	equal(t, "section", *v.Section, "liga")
	equal(t, "premium", *v.IsPremium, true)
	equal(t, "text", *v.CleanTextKey, "abola/clean/1")
	equal(t, "published", *v.PublishedAt, *own.PublishedAt)
	equal(t, "first seen", v.FirstSeenAt, base)
	equal(t, "updated", v.UpdatedAt, base)
	equalList(t, "clubs", v.Clubs, []string{"benfica", "porto"})
	equal(t, "status", status(t, s, id), "clean")
	equal(t, "raw", query[string](t, s, `SELECT title_raw || ' ' || raw_text_key FROM articles`), "Raw 2 abola/raw/1")
	equal(t, "links", count(t, s, "article_links"), 2)
	equal(t, "jobs", count(t, s, "cleaning_jobs"), 0)
	equal(t, "old job", complete(t, s, pending, "x").Stale, true)

	// Both addresses are known from now on.
	equal(t, "same link", save(t, s, own), news.SaveResult{ID: id})
	equal(t, "same backup link", save(t, s, backup), news.SaveResult{ID: id})
}

func TestBackupArticleJoinsTheNewspaperArticle(t *testing.T) {
	s := newStore(t)
	own := article("abola", "1")
	id := saveClean(t, s, own, "Same").VisibleID
	own.Title = "Raw changed" // its own cleaning must stay
	own.SeenAt = own.SeenAt.Add(time.Minute)
	pending := saveAndClaim(t, s, own)

	backup := article(news.Backup, "2")
	backup.Tags, backup.SeenAt = []string{"porto"}, base
	equal(t, "result", saveClean(t, s, backup, "same"), news.CompleteResult{VisibleID: id, Changed: true})
	v := visible(t, s, id)
	equal(t, "title", v.Title, "Same")
	equal(t, "url", v.URL, own.URL)
	equal(t, "text", *v.CleanTextKey, "abola/clean/1")
	equal(t, "first seen", v.FirstSeenAt, base)
	equal(t, "updated", v.UpdatedAt, own.SeenAt)
	equalList(t, "clubs", v.Clubs, []string{"benfica", "porto"})
	equal(t, "own job", complete(t, s, pending, "Newer"), news.CompleteResult{VisibleID: id, Changed: true})
	equal(t, "articles", count(t, s, "articles"), 1)
}

func TestVisibleArticleThatBecomesTheSameIsRemoved(t *testing.T) {
	s := newStore(t)
	id := saveClean(t, s, article(news.Backup, "1"), "Same").VisibleID
	own := article("abola", "1")
	removed := saveClean(t, s, own, "Other").VisibleID
	own.Title = "Raw changed"
	res := saveClean(t, s, own, "Same")
	equal(t, "result", res, news.CompleteResult{VisibleID: id, Changed: true, RemovedID: removed})
	if visible(t, s, removed) != nil {
		t.Error("the article is still visible")
	}
}

func TestDifferentNewsStaysApart(t *testing.T) {
	later := func(d time.Duration) func(*news.Raw) {
		return func(a *news.Raw) { a.PublishedAt, a.SeenAt = new(base.Add(d)), base.Add(d+time.Minute) }
	}
	tests := map[string]struct {
		change func(*news.Raw)
		title  string
		joined bool
	}{
		"same":                  {func(*news.Raw) {}, "Resumo da jornada", true},
		"other title":           {func(*news.Raw) {}, "Resumo da jornada 2", false},
		"other newspaper":       {func(a *news.Raw) { a.Newspaper = "Record" }, "Resumo da jornada", false},
		"72 hours later":        {later(72 * time.Hour), "Resumo da jornada", true},
		"more than 72 hours":    {later(72*time.Hour + time.Millisecond), "Resumo da jornada", false},
		"72 hours before":       {later(-72 * time.Hour), "Resumo da jornada", true},
		"more than that before": {later(-72*time.Hour - time.Millisecond), "Resumo da jornada", false},
		"same website": {func(a *news.Raw) {
			a.Website, a.URL = news.Backup, "https://sapo.example/other"
		}, "Resumo da jornada", false},
	}
	for name, tc := range tests {
		t.Run(name, func(t *testing.T) {
			s := newStore(t)
			id := saveClean(t, s, article(news.Backup, "1"), "Resumo da Jornada").VisibleID
			a := article("abola", "1")
			tc.change(&a)
			res := saveClean(t, s, a, tc.title)
			equal(t, "joined", res.VisibleID == id, tc.joined)
			equal(t, "new", res.New, !tc.joined)
		})
	}
}

func TestTitleWithoutLettersNeverJoins(t *testing.T) {
	s := newStore(t)
	saveClean(t, s, article(news.Backup, "1"), "...")
	equal(t, "new", saveClean(t, s, article("abola", "1"), "...").New, true)
}

func TestArticleThatIsNotVisibleIsNoMatch(t *testing.T) {
	s := newStore(t)
	saveAndClaim(t, s, article(news.Backup, "1"))
	equal(t, "new", saveClean(t, s, article("abola", "1"), "Raw 1").New, true)
}

func TestClosestArticleWins(t *testing.T) {
	s := newStore(t)
	add := func(path string, at time.Duration) int64 {
		a := article(news.Backup, path)
		a.PublishedAt, a.SeenAt = new(base.Add(at)), base.Add(at)
		return saveClean(t, s, a, "Same").VisibleID
	}
	add("far", -10*time.Hour)
	low := add("low", -2*time.Hour)
	add("high", 2*time.Hour) // as close as "low", with a higher id
	equal(t, "survivor", saveClean(t, s, article("abola", "1"), "Same").VisibleID, low)
}
