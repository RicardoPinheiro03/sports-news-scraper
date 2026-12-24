package app

import (
	"fmt"
	"log/slog"
	"math/rand/v2"
	"net"
	"reflect"
	"slices"
	"strings"
	"testing"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/config"
	pb "github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/normalizerpb"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/queue"
)

// begin starts one middleware that is ready.
func begin(t *testing.T) (*world, *instance) {
	t.Helper()
	t.Parallel()
	w := newWorld(t)
	app := w.start()
	app.waitReady(200)
	return w, app
}

func (w *world) field(id int64, name string) any {
	w.t.Helper()
	card, err := w.card(id)
	w.must(err)
	return card[name]
}

func (w *world) onlyID() int64 {
	w.t.Helper()
	return int64(w.number(`SELECT id FROM articles`))
}

func TestFreeArticle(t *testing.T) {
	w, app := begin(t)
	m := w.free("abola", "golo", "porto", "benfica")
	w.publish(m)
	w.settled(1)
	id := w.onlyID()
	w.waitLive(fmt.Sprint("new ", id))
	w.finished(1, app)

	card, err := w.card(id)
	w.must(err)
	want := map[string]any{
		"id": float64(id), "newspaper": "A Bola", "title": marker + " & golo", "url": "https://abola.example/golo",
		"website": "abola", "section": "futebol", "is_premium": false,
		"published_at": "2026-03-01T12:00:00Z", "first_seen_at": "2026-03-01T12:01:00Z",
		"updated_at": "2026-03-01T12:01:00Z", "sort_at": "2026-03-01T12:00:00Z",
		"clubs": []any{"benfica", "porto"},
		"blocks": []any{
			map[string]any{"type": "subheading", "text": marker},
			map[string]any{"type": "paragraph", "text": "Texto golo " + w.cfg.RedisPrefix},
			map[string]any{"type": "list", "ordered": false, "items": []any{"um", "dois"}},
		},
	}
	if !reflect.DeepEqual(card, want) {
		t.Errorf("got  %v\nwant %v", card, want)
	}
	var rawKey string
	w.must(w.db.QueryRow(t.Context(), `SELECT raw_text_key FROM articles`).Scan(&rawKey))
	raw, err := w.object(rawKey)
	w.must(err)
	if !strings.HasPrefix(rawKey, "abola/raw/") || string(raw) != m["content_raw"] {
		t.Errorf("the raw text in %s is %q", rawKey, raw)
	}
}

func TestPremiumArticle(t *testing.T) {
	w, app := begin(t)
	// Even if a scraper sends the text by mistake, it must not be saved.
	w.publish(w.free("record", "premium", "sporting").with("is_premium", true))
	w.settled(1)
	id := w.onlyID()
	w.waitLive(fmt.Sprint("new ", id))
	w.finished(1, app)
	if n := w.number(`SELECT count(*) FROM articles WHERE raw_text_key IS NULL AND clean_text_key IS NULL AND is_premium`); n != 1 {
		t.Error("the premium article has a text")
	}
	if w.field(id, "blocks") != nil || w.field(id, "is_premium") != true {
		t.Error("the premium article is wrong in Redis")
	}
}

func TestCheckReport(t *testing.T) {
	w, app := begin(t)
	report := `{"website":"record","started_at":"2026-03-01T12:00:00Z","ended_at":"2026-03-01T12:00:09Z",
		"found":20,"new":3,"failed":1,"error":null}`
	w.publishBody("check.record", []byte(report))
	w.publishBody("check.record", []byte(report))
	w.publishBody("check.abola", []byte(`{"website":"abola","started_at":"2026-03-01T12:00:00Z",
		"ended_at":"2026-03-01T12:00:01Z","error":"blocked"}`))
	w.waitNumber(2, `SELECT count(*) FROM checks`)
	w.finished(0, app)
	if n := w.number(`SELECT count(*) FROM checks WHERE website = 'record' AND found = 20 AND new = 3 AND failed = 1 AND error IS NULL`); n != 1 {
		t.Error("the report of record is wrong")
	}
	if n := w.number(`SELECT count(*) FROM website_status WHERE website = 'abola' AND last_success_at IS NULL AND last_check_at IS NOT NULL`); n != 1 {
		t.Error("the failed check of abola is wrong")
	}
}

func TestSameMessageTwice(t *testing.T) {
	w, app := begin(t)
	m := w.free("abola", "golo", "benfica")
	w.publish(m, m)
	w.settled(1)
	w.publish(m)
	w.finished(1, app)
	w.waitLive(fmt.Sprint("new ", w.onlyID()))
	if n := w.normalizer.Calls(); n != 1 {
		t.Errorf("%d calls of the normalizer", n)
	}
}

func TestAnotherClub(t *testing.T) {
	w, app := begin(t)
	w.publish(w.free("abola", "golo", "benfica"))
	w.settled(1)
	w.publish(w.free("abola", "golo", "porto"))
	w.waitNumber(2, `SELECT count(*) FROM article_clubs`)
	w.finished(1, app)
	id := w.onlyID()
	w.waitLive(fmt.Sprint("new ", id), fmt.Sprint("changed ", id))
	if clubs := w.field(id, "clubs"); !reflect.DeepEqual(clubs, []any{"benfica", "porto"}) {
		t.Errorf("the clubs are %v", clubs)
	}
	if n := w.normalizer.Calls(); n != 1 {
		t.Errorf("%d calls of the normalizer", n)
	}
}

func TestChangedArticle(t *testing.T) {
	w, app := begin(t)
	old := w.free("abola", "golo", "benfica")
	w.publish(old)
	w.settled(1)
	id := w.onlyID()
	w.publish(old.with("title_raw", marker+" outra vez").
		with("content_raw", "<p>Novo "+w.cfg.RedisPrefix+"</p>").
		with("seen_at", "2026-03-01T14:00:00+01:00"))
	w.waitLive(fmt.Sprint("new ", id), fmt.Sprint("changed ", id))
	w.finished(1, app)
	for name, want := range map[string]any{
		"title": marker + " outra vez", "first_seen_at": "2026-03-01T12:01:00Z", "updated_at": "2026-03-01T13:00:00Z",
		"blocks": []any{map[string]any{"type": "paragraph", "text": "Novo " + w.cfg.RedisPrefix}},
	} {
		if got := w.field(id, name); !reflect.DeepEqual(got, want) {
			t.Errorf("%s is %v, want %v", name, got, want)
		}
	}
}

// The old text must disappear at once, not only after the cleaning.
func TestFreeArticleBecomesPremium(t *testing.T) {
	w, app := begin(t)
	old := w.free("abola", "golo", "benfica")
	w.publish(old)
	w.settled(1)
	id := w.onlyID()
	w.waitLive(fmt.Sprint("new ", id))
	w.normalizer.Stop()
	w.publish(old.with("is_premium", true).with("content_raw", nil).with("seen_at", "2026-03-01T13:00:00Z"))
	w.waitLive(fmt.Sprint("new ", id), fmt.Sprint("changed ", id))
	if blocks := w.field(id, "blocks"); blocks != nil {
		t.Error("the text of a premium article is still in Redis")
	}
	w.must(w.normalizer.Start())
	w.finished(1, app)
}

// Many short paragraphs make the saved text much larger than the answer of the normalizer.
func TestTooLargeCleanText(t *testing.T) {
	w, app := begin(t)
	block := &pb.Block{Kind: &pb.Block_Paragraph{Paragraph: &pb.Paragraph{Text: "a"}}}
	w.normalizer.SetAnswer(&pb.NormalizeResponse{Title: marker, Blocks: slices.Repeat([]*pb.Block{block}, 300_000)})
	w.publish(w.free("abola", "grande", "benfica"))
	w.waitNumber(1, `SELECT count(*) FROM articles WHERE status = 'failed'`)
	w.waitNumber(1, `SELECT count(*) FROM cleaning_jobs WHERE last_error = 'clean text is too large' AND deferrals = 0`)

	w.normalizer.SetAnswer(nil)
	w.publish(w.free("abola", "golo", "benfica"))
	w.waitNumber(1, `SELECT count(*) FROM articles WHERE status = 'clean'`)
	app.stop()
}

func TestSameNewsFromSapo(t *testing.T) {
	for name, order := range map[string][]string{
		"newspaper first": {"record", "sapo"},
		"SAPO first":      {"sapo", "record"},
	} {
		t.Run(name, func(t *testing.T) {
			w, app := begin(t)
			for i, website := range order {
				club := map[string]string{"record": "benfica", "sapo": "porto"}[website]
				w.publish(w.free(website, "golo", club).
					with("title_raw", map[string]string{"record": marker + ": Golaço!", "sapo": marker + " golaco"}[website]).
					with("seen_at", published.Add(time.Duration(i+1)*time.Minute).Format(time.RFC3339)))
				w.waitNumber(i+1, `SELECT count(*) FROM article_links`)
				w.settled(1)
			}
			w.finished(1, app)
			id := w.onlyID()
			w.waitLive(fmt.Sprint("new ", id), fmt.Sprint("changed ", id))
			for name, want := range map[string]any{
				"title": marker + ": Golaço!", "website": "record", "url": "https://record.example/golo",
				"clubs": []any{"benfica", "porto"}, "first_seen_at": "2026-03-01T12:01:00Z",
			} {
				if got := w.field(id, name); !reflect.DeepEqual(got, want) {
					t.Errorf("%s is %v, want %v", name, got, want)
				}
			}
		})
	}
}

func TestHarmfulTextStaysData(t *testing.T) {
	w, app := begin(t)
	const attack = `<script>alert(1)</script>'); DROP TABLE articles; --`
	escaped := strings.NewReplacer("<", "&lt;", ">", "&gt;").Replace(attack)
	w.publish(w.free("abola", "golo", "benfica").
		with("title_raw", marker+escaped).
		with("content_raw", "<p>"+escaped+w.cfg.RedisPrefix+`</p><script>steal()</script>`))
	w.finished(1, app)
	id := w.onlyID()
	if got := w.field(id, "title"); got != marker+attack {
		t.Errorf("the title is %q", got)
	}
	want := []any{map[string]any{"type": "paragraph", "text": attack + w.cfg.RedisPrefix}}
	if got := w.field(id, "blocks"); !reflect.DeepEqual(got, want) {
		t.Errorf("the blocks are %v", got)
	}
}

func TestUnreadableMessage(t *testing.T) {
	w, app := begin(t)
	bad := `{"title_raw":"` + marker + `"`
	w.publishBody("article.abola", []byte(bad))
	w.publishBody("check.abola", []byte("[]"))
	w.publish(w.free("abola", "golo", "benfica"))
	w.eventually(func() error {
		if n := w.waiting(w.cfg.Topology.Failed); n != 2 {
			return fmt.Errorf("%d messages in the failed queue", n)
		}
		return nil
	})
	w.finished(1, app)
	bodies := map[string]string{}
	w.channel(func(ch *amqp.Channel) error {
		for range 2 {
			d, _, err := ch.Get(w.cfg.Topology.Failed, true)
			if err != nil {
				return err
			}
			key, _ := d.Headers["x-routing-key"].(string)
			bodies[key] = string(d.Body)
		}
		return nil
	})
	if want := map[string]string{"article.abola": bad, "check.abola": "[]"}; !reflect.DeepEqual(bodies, want) {
		t.Errorf("the failed queue has %v", bodies)
	}
}

func TestRetryFailed(t *testing.T) {
	w, app := begin(t)
	w.normalizer.SetError(status.Error(codes.InvalidArgument, marker), -1)
	w.publish(w.free("abola", "golo", "benfica"), w.free("abola", "falta", "benfica"))
	w.waitNumber(2, `SELECT count(*) FROM articles WHERE status = 'failed'`)
	w.normalizer.SetError(nil, 0)
	if n, err := RetryFailed(t.Context(), w.cfg); n != 2 || err != nil {
		t.Errorf("got %d, %v", n, err)
	}
	w.finished(2, app)
	if n, err := RetryFailed(t.Context(), w.cfg); n != 0 || err != nil {
		t.Errorf("the second time: got %d, %v", n, err)
	}
}

func TestTwoAppsShareTheWork(t *testing.T) {
	w, first := begin(t)
	second := w.start()
	second.waitReady(200)

	const articles, messages = 60, 200
	var all []message
	clubs := []string{"benfica", "porto", "sporting"}
	for i := range messages {
		n := i % articles
		website := []string{"abola", "record"}[n%2]
		all = append(all, w.free(website, fmt.Sprint("n", n), clubs[i/articles%3]))
	}
	rand.Shuffle(len(all), func(i, j int) { all[i], all[j] = all[j], all[i] })
	w.publish(all...)
	w.waitNumber(3*articles, `SELECT count(*) FROM article_clubs`)
	w.finished(articles, first, second)
	if n := w.number(`SELECT count(DISTINCT url) FROM article_links`); n != articles {
		t.Errorf("%d addresses, want %d", n, articles)
	}
	w.newOnce()
	var fresh int
	for _, e := range w.live() {
		if strings.HasPrefix(e, "new ") {
			fresh++
		}
	}
	if fresh != articles {
		t.Errorf("%d live messages for new articles, want %d", fresh, articles)
	}
}

func TestBadSettings(t *testing.T) {
	const secret = "hidden-password"
	busy, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = busy.Close() }()
	// Port 1 has no service, and a bad setting is found before the first connection.
	good := config.Config{
		RabbitMQURL: "amqp://127.0.0.1:1/", DatabaseURL: "postgres://127.0.0.1:1/db", RedisURL: "redis://127.0.0.1:1",
		NormalizerAddr: "127.0.0.1:1", S3Endpoint: "http://127.0.0.1:1", S3Region: "garage", S3Bucket: "articles",
		S3AccessKey: "a", S3SecretKey: "b", HTTPAddr: "127.0.0.1:0", Topology: queue.DefaultTopology(),
	}
	for name, change := range map[string]func(*config.Config){
		"database":  func(c *config.Config) { c.DatabaseURL = "postgres://user:" + secret + "@host:port/db" },
		"redis":     func(c *config.Config) { c.RedisURL = "http://user:" + secret + "@host" },
		"rabbitmq":  func(c *config.Config) { c.RabbitMQURL = "http://user:" + secret + "@host" },
		"storage":   func(c *config.Config) { c.S3Endpoint = "ftp://user:" + secret + "@host" },
		"http port": func(c *config.Config) { c.HTTPAddr = busy.Addr().String() },
	} {
		t.Run(name, func(t *testing.T) {
			cfg := good
			change(&cfg)
			err := Run(t.Context(), cfg, slog.New(slog.DiscardHandler))
			if err == nil || strings.Contains(err.Error(), secret) {
				t.Errorf("got %v", err)
			}
		})
	}
	if _, err := RetryFailed(t.Context(), good); err == nil {
		t.Error("RetryFailed gives no error without a database")
	}
}

func TestFailedPartEndsTheProgram(t *testing.T) {
	t.Parallel()
	w := newWorld(t)
	listener, err := (&net.ListenConfig{}).Listen(t.Context(), "tcp", "127.0.0.1:0")
	w.must(err)
	app := w.startOn(listener)
	app.waitReady(200)
	_ = listener.Close()
	select {
	case <-app.done:
	case <-time.After(patience):
		t.Fatal("the program still runs")
	}
	if app.err == nil || !strings.HasPrefix(app.err.Error(), "health server: ") {
		t.Errorf("got %v", app.err)
	}
	app.err = nil // stop does not expect it
}
