package store

import (
	"fmt"
	"slices"
	"sync"
	"testing"
	"time"

	"golang.org/x/sync/errgroup"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/news"
)

// twoPods gives two stores with their own connections to one database.
func twoPods(t *testing.T) [2]*Store {
	t.Helper()
	database := newDatabase(t)
	pods := [2]*Store{open(t, database), open(t, database)}
	must(t, pods[0].Migrate(t.Context()))
	return pods
}

func TestSameAddressSavedTogetherIsOneArticle(t *testing.T) {
	pods := twoPods(t)
	var g errgroup.Group
	results := make([]news.SaveResult, 40)
	for i := range results {
		g.Go(func() (err error) {
			a := article("abola", "1")
			// Unknown clubs in different orders, to look for deadlocks.
			a.Tags = []string{fmt.Sprintf("x%d", i%5), fmt.Sprintf("x%d", (i+3)%5)}
			results[i], err = pods[i%2].SaveRaw(t.Context(), a, new("abola/raw/1"))
			return err
		})
	}
	must(t, g.Wait())
	created := 0
	for _, r := range results {
		equal(t, "id", r.ID, results[0].ID)
		if r.NeedsCleaning {
			created++
		}
	}
	equal(t, "created", created, 1)
	equal(t, "articles", count(t, pods[0], "articles"), 1)
	equal(t, "jobs", count(t, pods[0], "cleaning_jobs"), 1)
	equal(t, "clubs", count(t, pods[0], "article_clubs"), 5)
}

func TestNewClubsInAnyOrderDoNotDeadlock(t *testing.T) {
	pods := twoPods(t)
	const rounds, clubs = 20, 30
	for round := range rounds {
		var tags []string
		for i := range clubs {
			tags = append(tags, fmt.Sprintf("round%d-%02d", round, i))
		}
		reversed := slices.Clone(tags)
		slices.Reverse(reversed)
		var g errgroup.Group
		for i, order := range [][]string{tags, reversed, tags, reversed} {
			g.Go(func() error {
				a := article("abola", fmt.Sprintf("%d-%d", round, i))
				a.Tags = order
				_, err := pods[i%2].SaveRaw(t.Context(), a, nil)
				return err
			})
		}
		must(t, g.Wait())
	}
	equal(t, "clubs", count(t, pods[0], "article_clubs"), rounds*clubs*4)
}

func TestPairCompletedTogetherIsOneArticle(t *testing.T) {
	pods := twoPods(t)
	for round := range 20 {
		backup, own := article(news.Backup, fmt.Sprint(round)), article("abola", fmt.Sprint(round))
		jobs := [2]news.Job{saveAndClaim(t, pods[0], backup), saveAndClaim(t, pods[0], own)}
		var results [2]news.CompleteResult
		var g errgroup.Group
		for i := range jobs {
			g.Go(func() (err error) {
				results[i], err = pods[i].CompleteJob(t.Context(), jobs[i], fmt.Sprintf("Round %d", round), nil)
				return err
			})
		}
		must(t, g.Wait())
		equal(t, "survivor", results[0].VisibleID, results[1].VisibleID)
		equal(t, "exactly one is new", results[0].New != results[1].New, true)
		equal(t, "articles", count(t, pods[0], "articles"), round+1)
		v := visible(t, pods[0], results[0].VisibleID)
		equal(t, "website", v.Website, "abola")
		equal(t, "raw key", query[string](t, pods[0], `SELECT raw_text_key FROM articles WHERE id = $1`, v.ID), "abola/raw/1")
	}
}

func TestTwoPodsNeverClaimTheSameJob(t *testing.T) {
	pods := twoPods(t)
	const total = 50
	for i := range total {
		save(t, pods[0], article("abola", fmt.Sprint(i)))
	}
	var mu sync.Mutex
	claimed := map[int64]int{}
	var g errgroup.Group
	for i := range 8 {
		g.Go(func() error {
			for {
				job, err := pods[i%2].ClaimJob(t.Context(), lease)
				if err != nil || job == nil {
					return err
				}
				mu.Lock()
				claimed[job.ArticleID]++
				mu.Unlock()
			}
		})
	}
	must(t, g.Wait())
	// A worker can stop early while others hold the last rows, but all jobs are taken once.
	equal(t, "claimed", len(claimed), total)
	for id, n := range claimed {
		if n != 1 {
			t.Errorf("the job of article %d was claimed %d times", id, n)
		}
	}
}

// The title of a job always belongs to its token, also when the article changes just then.
func TestClaimDuringAChangeIsNeverMixed(t *testing.T) {
	pods := twoPods(t)
	a := article("abola", "1")
	save(t, pods[0], a)
	var g errgroup.Group
	done := make(chan struct{})
	g.Go(func() error {
		defer close(done)
		for i := range 200 {
			a.Title, a.SeenAt = fmt.Sprintf("Raw version %d", i), a.SeenAt.Add(time.Second)
			if _, err := pods[0].SaveRaw(t.Context(), a, nil); err != nil {
				return err
			}
		}
		return nil
	})
	g.Go(func() error {
		for {
			select {
			case <-done:
				return nil
			default:
			}
			job, err := pods[1].ClaimJob(t.Context(), 0)
			if err != nil {
				return err
			}
			if job == nil {
				continue
			}
			// If the answer is accepted, the title of the job is the current one.
			res, err := pods[1].CompleteJob(t.Context(), *job, job.Title, nil)
			if err != nil {
				return err
			}
			if !res.Stale {
				var raw, title string
				if err := pods[1].pool.QueryRow(t.Context(), `
					SELECT title_raw, title FROM articles WHERE status = 'clean'
					UNION ALL SELECT '', '' LIMIT 1`).Scan(&raw, &title); err != nil {
					return err
				}
				if raw != title {
					return fmt.Errorf("the title %q was saved for %q", title, raw)
				}
			}
		}
	})
	must(t, g.Wait())
}

func TestChangeDuringTheCleaningKeepsTheNewJob(t *testing.T) {
	pods := twoPods(t)
	a := article("abola", "1")
	job := saveAndClaim(t, pods[0], a)
	a.Title = "Raw 2"

	// The change holds the row of the article while CompleteJob starts.
	tx, err := pods[0].pool.Begin(t.Context())
	must(t, err)
	_, err = tx.Exec(t.Context(), `UPDATE articles SET title_raw = 'Raw 2' WHERE id = $1`, job.ArticleID)
	must(t, err)
	must(t, newJob(t.Context(), tx, job.ArticleID))
	result := make(chan news.CompleteResult, 1)
	var g errgroup.Group
	g.Go(func() error {
		res, err := pods[1].CompleteJob(t.Context(), job, "Old", nil)
		result <- res
		return err
	})
	waitForBlocked(t, pods[0], 1)
	must(t, tx.Commit(t.Context()))
	must(t, g.Wait())
	equal(t, "result", <-result, news.CompleteResult{Stale: true})
	equal(t, "new job", claim(t, pods[0]).Title, "Raw 2")
}

func TestJoinWhileTheSameAddressIsSaved(t *testing.T) {
	pods := twoPods(t)
	id := saveClean(t, pods[0], article(news.Backup, "1"), "Same").VisibleID
	own := article("abola", "1")
	job := saveAndClaim(t, pods[0], own)

	// Hold the surviving article, so that the join stops after it locked its own article.
	tx, err := pods[0].pool.Begin(t.Context())
	must(t, err)
	_, err = tx.Exec(t.Context(), `SELECT FROM articles WHERE id = $1 FOR UPDATE`, id)
	must(t, err)
	var g errgroup.Group
	g.Go(func() error {
		_, err := pods[1].CompleteJob(t.Context(), job, "Same", nil)
		return err
	})
	waitForBlocked(t, pods[0], 1)

	// This one finds the old article, waits for it, and must then follow the address.
	own.Tags = []string{"porto"}
	var saved news.SaveResult
	g.Go(func() (err error) {
		saved, err = pods[1].SaveRaw(t.Context(), own, new("abola/raw/1"))
		return err
	})
	waitForBlocked(t, pods[0], 2)
	must(t, tx.Commit(t.Context()))
	must(t, g.Wait())
	equal(t, "saved", saved, news.SaveResult{ID: id, Announce: true})
	equal(t, "articles", count(t, pods[0], "articles"), 1)
	equalList(t, "clubs", visible(t, pods[0], id).Clubs, []string{"benfica", "porto"})
}

// Everything at once: no deadlock, no lost article, no duplicate.
func TestManyWritersTogether(t *testing.T) {
	pods := twoPods(t)
	const pairs = 15
	var savers, cleaners errgroup.Group
	for i := range pairs * 4 {
		savers.Go(func() error {
			website := "abola"
			if i%2 == 0 {
				website = news.Backup
			}
			a := article(website, fmt.Sprint(i/2%pairs))
			a.Tags = []string{fmt.Sprintf("x%d", i%7), fmt.Sprintf("x%d", i%3)}
			_, err := pods[i%2].SaveRaw(t.Context(), a, nil)
			return err
		})
	}
	saved := make(chan struct{})
	for i := range 4 {
		cleaners.Go(func() error {
			for {
				last := false
				select {
				case <-saved:
					last = true
				default:
				}
				job, err := pods[i%2].ClaimJob(t.Context(), lease)
				if err != nil {
					return err
				}
				if job == nil {
					if last {
						return nil
					}
					continue
				}
				if _, err := pods[i%2].CompleteJob(t.Context(), *job, job.Title, nil); err != nil {
					return err
				}
			}
		})
	}
	err := savers.Wait()
	close(saved)
	must(t, err)
	must(t, cleaners.Wait())
	equal(t, "articles", count(t, pods[0], "articles"), pairs)
	equal(t, "links", count(t, pods[0], "article_links"), pairs*2)
	equal(t, "jobs", count(t, pods[0], "cleaning_jobs"), 0)
	equal(t, "visible", count(t, pods[0], "visible_articles WHERE website = 'abola'"), pairs)
}
