package store

import (
	"testing"
	"time"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

func TestClaimJobNothingToDo(t *testing.T) {
	s := newStore(t)
	if job := claim(t, s); job != nil {
		t.Errorf("got %v, want nil", job)
	}
}

func TestClaimJobOldestFirstAndOnlyOnce(t *testing.T) {
	s := newStore(t)
	first, second := save(t, s, article("abola", "1")).ID, save(t, s, article("abola", "2")).ID
	exec(t, s, `UPDATE cleaning_jobs SET next_at = now() - interval '1 hour' WHERE article_id = $1`, second)
	equal(t, "first job", claim(t, s).ArticleID, second)
	equal(t, "second job", claim(t, s).ArticleID, first)
	if job := claim(t, s); job != nil {
		t.Errorf("got %v, want nil", job)
	}
}

func TestClaimJobAgainAfterTheLease(t *testing.T) {
	s := newStore(t)
	job := saveAndClaim(t, s, article("abola", "1"))
	left := query[float64](t, s, `SELECT extract(epoch FROM next_at - now())::float8 FROM cleaning_jobs`)
	if left < 30 || left > lease.Seconds() {
		t.Errorf("the lease ends in %v seconds", left)
	}
	exec(t, s, `UPDATE cleaning_jobs SET next_at = now()`) // the lease is over
	again := claim(t, s)
	if again == nil || again.Token != job.Token {
		t.Errorf("got %v, want the same job", again)
	}
}

func TestClaimJobUsesTheNewspaperWebsite(t *testing.T) {
	s := newStore(t)
	saveClean(t, s, article(news.Backup, "1"), "Same")
	own := article("zzz", "1") // after "sapo" in the alphabet
	saveClean(t, s, own, "Same")
	own.Title, own.SeenAt = "Raw 2", own.SeenAt.Add(time.Hour)
	save(t, s, own)
	equal(t, "website", claim(t, s).Website, "zzz")
}

func TestRetryJob(t *testing.T) {
	s := newStore(t)
	job := saveAndClaim(t, s, article("abola", "1"))
	must(t, s.RetryJob(t.Context(), job, time.Hour, true, "timeout"))
	if got := claim(t, s); got != nil {
		t.Fatalf("got %v before the delay is over", got)
	}
	must(t, s.RetryJob(t.Context(), job, 0, false, "stopped"))
	equal(t, "counted", claim(t, s).Attempts, 1)
	equal(t, "row", query[bool](t, s, `SELECT deferrals = 1 AND last_error = 'stopped' FROM cleaning_jobs`), true)
	equal(t, "status", status(t, s, job.ArticleID), "raw")
}

func TestFailJobAndRetryFailed(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	id := saveClean(t, s, a, "Clean").VisibleID
	a.Title = "Raw 2"
	job := saveAndClaim(t, s, a)
	must(t, s.RetryJob(t.Context(), job, 0, true, "timeout"))
	must(t, s.FailJob(t.Context(), job, "layout changed"))
	equal(t, "status", status(t, s, id), "failed")
	equal(t, "reason", query[string](t, s, `SELECT last_error FROM cleaning_jobs`), "layout changed")
	equal(t, "old version", visible(t, s, id).Title, "Clean")
	if got := claim(t, s); got != nil {
		t.Fatalf("got %v for a failed article", got)
	}

	n, err := s.RetryFailed(t.Context())
	must(t, err)
	equal(t, "retried", n, 1)
	equal(t, "status", status(t, s, id), "raw")
	again := claim(t, s)
	if again == nil || again.Token == job.Token || again.Attempts != 0 {
		t.Errorf("got %v, want a fresh job", again)
	}
	n, err = s.RetryFailed(t.Context())
	must(t, err)
	equal(t, "nothing failed", n, 0)
}

func TestFailedArticleThatChangesIsCleanedAgain(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	must(t, s.FailJob(t.Context(), saveAndClaim(t, s, a), "layout changed"))
	a.Title = "Raw 2"
	job := saveAndClaim(t, s, a)
	equal(t, "status", status(t, s, job.ArticleID), "raw")
	equal(t, "new", complete(t, s, job, "Clean").New, true)
}

func TestOldTokenChangesNothing(t *testing.T) {
	s := newStore(t)
	a := article("abola", "1")
	old := saveAndClaim(t, s, a)
	a.Title = "Raw 2"
	save(t, s, a) // changes during the cleaning
	must(t, s.RetryJob(t.Context(), old, time.Hour, true, "timeout"))
	must(t, s.FailJob(t.Context(), old, "layout changed"))
	equal(t, "complete", complete(t, s, old, "Old"), news.CompleteResult{Stale: true})
	equal(t, "status", status(t, s, old.ArticleID), "raw")
	if visible(t, s, old.ArticleID) != nil {
		t.Error("the old answer was saved")
	}
	job := claim(t, s)
	if job == nil || job.Title != "Raw 2" || job.Attempts != 0 {
		t.Fatalf("got %v, want the new job", job)
	}
	equal(t, "new answer", complete(t, s, *job, "New").New, true)
	equal(t, "twice", complete(t, s, *job, "New").Stale, true)
	equal(t, "unknown article", complete(t, s, news.Job{ArticleID: 999}, "x").Stale, true)
	must(t, s.FailJob(t.Context(), news.Job{ArticleID: 999}, "x"))
}
