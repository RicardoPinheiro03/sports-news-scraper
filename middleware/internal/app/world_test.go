package app

import (
	"bytes"
	"cmp"
	"context"
	"crypto/rand"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"os"
	"reflect"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/aws/aws-sdk-go-v2/credentials"
	"github.com/aws/aws-sdk-go-v2/service/s3"
	"github.com/jackc/pgx/v5"
	amqp "github.com/rabbitmq/amqp091-go"
	"github.com/redis/go-redis/v9"

	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/config"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/fakenormalizer"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/queue"
	"github.com/RicardoPinheiro03/sports-news-scraper/middleware/internal/testnet"
)

const (
	patience = 30 * time.Second // how long a test waits for something that must happen
	lease    = 3 * time.Second

	accessKey = "GK000000000000000000000001"
	secretKey = "0000000000000000000000000000000000000000000000000000000000000001"

	// marker is in every made-up title and text, so that a test can look for it in the logs.
	marker = "Inventado"
)

var published = time.Date(2026, 3, 1, 12, 0, 0, 0, time.UTC)

// logs collects the log of all apps of a test.
type logs struct {
	mu  sync.Mutex
	buf bytes.Buffer
}

func (l *logs) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.buf.Write(p)
}

func (l *logs) String() string {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.buf.String()
}

// world has the real services with names that no other test uses. The apps reach them
// through proxies, and the test itself without.
type world struct {
	t    *testing.T
	cfg  config.Config
	logs *logs

	postgresProxy, rabbitProxy, redisProxy, storageProxy *testnet.Proxy
	normalizer                                           *fakenormalizer.Server

	db      *pgx.Conn
	broker  *amqp.Connection
	redis   *redis.Client
	storage *s3.Client

	mu     sync.Mutex
	events []string // the live messages, such as "new 1"
}

func service(name, fallback string) *url.URL {
	u, err := url.Parse(cmp.Or(os.Getenv(name), fallback))
	if err != nil {
		panic(err)
	}
	return u
}

func newWorld(t *testing.T) *world {
	t.Helper()
	redisURL := service("TEST_REDIS_URL", "redis://127.0.0.1:56379")
	redisURL.Path = "/7"
	return newWorldWithRedis(t, redisURL)
}

func newWorldWithRedis(t *testing.T, redisURL *url.URL) *world {
	t.Helper()
	w := &world{t: t, logs: &logs{}}
	prefix := "app-" + strings.ToLower(rand.Text())
	t.Cleanup(func() {
		all := w.logs.String()
		for _, secret := range []string{marker, "guest:guest", "test:test", secretKey} {
			if strings.Contains(all, secret) {
				t.Errorf("the log contains %q", secret)
			}
		}
		if t.Failed() {
			t.Logf("the log:\n%s", all)
		}
	})
	through := func(u *url.URL) (string, *testnet.Proxy) {
		proxy := testnet.NewProxy(t, u.Host)
		changed := *u
		changed.Host = proxy.Addr()
		return changed.String(), proxy
	}
	w.cfg = config.Config{
		S3Region: "garage", S3Bucket: "articles", S3AccessKey: accessKey, S3SecretKey: secretKey,
		IngestWorkers: 2, CleanWorkers: 2, CleanAttempts: 5, NormalizerTimeout: 2 * time.Second,
		FeedSize: 500, ClubFeedSize: 100,
		RedisPrefix: prefix + ":", CleanLease: lease, CleanPoll: 200 * time.Millisecond,
		CacheInterval: 200 * time.Millisecond,
		Topology: queue.Topology{
			Exchange: prefix + "-news", Raw: prefix + "-raw", Checks: prefix + "-checks", Failed: prefix + "-failed",
		},
	}

	postgres := w.newDatabase(prefix)
	w.cfg.DatabaseURL, w.postgresProxy = through(postgres)
	rabbit := service("TEST_RABBITMQ_URL", "amqp://guest:guest@127.0.0.1:55672/")
	w.cfg.RabbitMQURL, w.rabbitProxy = through(rabbit)
	w.cfg.RedisURL, w.redisProxy = through(redisURL)
	storage := service("TEST_S3_ENDPOINT", "http://127.0.0.1:53900")
	w.cfg.S3Endpoint, w.storageProxy = through(storage)

	w.openBroker(rabbit)
	w.openRedis(redisURL)
	w.storage = s3.New(s3.Options{
		BaseEndpoint: new(storage.String()), Region: "garage", UsePathStyle: true,
		Credentials: credentials.NewStaticCredentialsProvider(accessKey, secretKey, ""),
	})
	var err error
	w.normalizer, err = fakenormalizer.New()
	w.must(err)
	t.Cleanup(w.normalizer.Stop)
	w.cfg.NormalizerAddr = w.normalizer.Addr()
	return w
}

func (w *world) must(err error) {
	w.t.Helper()
	if err != nil {
		w.t.Fatal(err)
	}
}

func (w *world) newDatabase(prefix string) *url.URL {
	w.t.Helper()
	server := service("TEST_POSTGRES_URL", "postgres://test:test@127.0.0.1:55432/test")
	name := strings.ReplaceAll(prefix, "-", "_")
	admin, err := pgx.Connect(w.t.Context(), server.String())
	w.must(err)
	_, err = admin.Exec(w.t.Context(), "CREATE DATABASE "+name)
	w.must(err)
	server.Path = "/" + name
	w.db, err = pgx.Connect(w.t.Context(), server.String())
	w.must(err)
	w.t.Cleanup(func() {
		_ = w.db.Close(context.Background())
		if _, err := admin.Exec(context.Background(), "DROP DATABASE "+name+" WITH (FORCE)"); err != nil {
			w.t.Errorf("drop the test database: %v", err)
		}
		_ = admin.Close(context.Background())
	})
	// The server has only 100 connections for all tests that run at the same time.
	server.RawQuery = "pool_max_conns=8"
	return server
}

func (w *world) openBroker(u *url.URL) {
	w.t.Helper()
	var err error
	w.broker, err = amqp.Dial(u.String())
	w.must(err)
	w.t.Cleanup(func() {
		w.channel(func(ch *amqp.Channel) error {
			for _, name := range []string{w.cfg.Topology.Raw, w.cfg.Topology.Checks, w.cfg.Topology.Failed} {
				if _, err := ch.QueueDelete(name, false, false, false); err != nil {
					return err
				}
			}
			return ch.ExchangeDelete(w.cfg.Topology.Exchange, false, false)
		})
		_ = w.broker.Close()
	})
}

func (w *world) openRedis(u *url.URL) {
	w.t.Helper()
	options, err := redis.ParseURL(u.String())
	w.must(err)
	w.redis = redis.NewClient(options)
	subscription := w.redis.Subscribe(w.t.Context(), w.cfg.RedisPrefix+"events")
	_, err = subscription.Receive(w.t.Context()) // now it is active
	w.must(err)
	messages := subscription.Channel()
	done := make(chan struct{})
	go func() {
		defer close(done)
		for m := range messages {
			var e struct {
				Type string `json:"type"`
				ID   int64  `json:"id"`
			}
			if err := json.Unmarshal([]byte(m.Payload), &e); err != nil {
				w.t.Errorf("bad live message: %v", err)
			}
			w.mu.Lock()
			w.events = append(w.events, fmt.Sprint(e.Type, " ", e.ID))
			w.mu.Unlock()
		}
	}()
	w.t.Cleanup(func() {
		_ = subscription.Close()
		<-done
		w.emptyRedis(context.Background())
		_ = w.redis.Close()
	})
}

func (w *world) emptyRedis(ctx context.Context) {
	for _, key := range w.redisKeys(ctx) {
		if err := w.redis.Del(ctx, key).Err(); err != nil {
			w.t.Error(err)
		}
	}
}

func (w *world) redisKeys(ctx context.Context) []string {
	w.t.Helper()
	var keys []string
	scan := w.redis.Scan(ctx, 0, w.cfg.RedisPrefix+"*", 1000).Iterator()
	for key := range scan.Vals(ctx) {
		keys = append(keys, key)
	}
	if err := scan.Err(); err != nil {
		w.t.Error(err)
	}
	slices.Sort(keys)
	return slices.Compact(keys)
}

// channel uses a new channel, because an error closes the channel.
func (w *world) channel(f func(*amqp.Channel) error) {
	w.t.Helper()
	ch, err := w.broker.Channel()
	if err != nil {
		w.t.Fatal(err)
	}
	defer func() { _ = ch.Close() }()
	if err := f(ch); err != nil {
		w.t.Error(err)
	}
}

// instance is one running middleware.
type instance struct {
	w      *world
	addr   string
	cancel context.CancelFunc
	done   chan struct{}
	err    error
}

func (w *world) start() *instance {
	w.t.Helper()
	listener, err := (&net.ListenConfig{}).Listen(w.t.Context(), "tcp", "127.0.0.1:0")
	w.must(err)
	return w.startOn(listener)
}

func (w *world) startOn(listener net.Listener) *instance {
	ctx, cancel := context.WithCancel(context.Background())
	i := &instance{w: w, addr: listener.Addr().String(), cancel: cancel, done: make(chan struct{})}
	log := slog.New(slog.NewJSONHandler(w.logs, &slog.HandlerOptions{Level: slog.LevelDebug}))
	go func() {
		defer close(i.done)
		i.err = run(ctx, w.cfg, log, listener)
	}()
	w.t.Cleanup(i.stop)
	return i
}

// stop asks the middleware to stop, and checks that it does so in time and without error.
func (i *instance) stop() {
	i.w.t.Helper()
	i.cancel()
	select {
	case <-i.done:
		if i.err != nil {
			i.w.t.Errorf("Run gave %v", i.err)
		}
	case <-time.After(25 * time.Second):
		i.w.t.Error("Run did not stop in time")
	}
}

func (i *instance) get(path string) (int, string) {
	i.w.t.Helper()
	req, err := http.NewRequestWithContext(i.w.t.Context(), http.MethodGet, "http://"+i.addr+path, nil)
	i.w.must(err)
	client := http.Client{Transport: &http.Transport{DisableKeepAlives: true}}
	resp, err := client.Do(req)
	i.w.must(err)
	defer func() { _ = resp.Body.Close() }()
	body, err := io.ReadAll(resp.Body)
	i.w.must(err)
	return resp.StatusCode, strings.TrimSpace(string(body))
}

// waitReady waits for this answer of /readyz. No names means that nothing is missing.
func (i *instance) waitReady(code int, missing ...string) {
	i.w.t.Helper()
	want, err := json.Marshal(map[string]any{"ready": code == 200, "missing": append([]string{}, missing...)})
	i.w.must(err)
	i.w.eventually(func() error {
		gotCode, body := i.get("/readyz")
		var got, wanted any
		if err := errors.Join(json.Unmarshal([]byte(body), &got), json.Unmarshal(want, &wanted)); err != nil {
			return err
		}
		if gotCode != code || !reflect.DeepEqual(got, wanted) {
			return fmt.Errorf("/readyz gives %d %s, want %d %s", gotCode, body, code, want)
		}
		return nil
	})
	if code, _ := i.get("/healthz"); code != 200 {
		i.w.t.Errorf("/healthz gives %d", code)
	}
}

// eventually calls f until it gives no error.
func (w *world) eventually(f func() error) {
	w.t.Helper()
	limit := time.Now().Add(patience)
	for {
		err := f()
		if err == nil {
			return
		}
		if time.Now().After(limit) {
			w.t.Fatalf("after %s: %v", patience, err)
		}
		time.Sleep(20 * time.Millisecond)
	}
}

func (w *world) waitLog(text string) {
	w.t.Helper()
	w.eventually(func() error {
		if !strings.Contains(w.logs.String(), text) {
			return fmt.Errorf("%q is not in the log", text)
		}
		return nil
	})
}

// message is the body of a message, with the fields of contracts/README.md of the scraper.
type message map[string]any

// free is a free article. The same name gives the same message.
func (w *world) free(website, name string, clubs ...string) message {
	return message{
		"newspaper": map[string]string{"abola": "A Bola", "record": "Record", "sapo": "Record"}[website],
		"website":   website, "url": "https://" + website + ".example/" + name,
		"title_raw": marker + " &amp; " + name, "tags": clubs, "section": "futebol", "is_premium": false,
		"published_at": published.Format(time.RFC3339), "seen_at": published.Add(time.Minute).Format(time.RFC3339),
		// The prefix makes the text, and so its key in the shared bucket, new for each test.
		"content_raw": fmt.Sprintf("<h2>%s</h2><p>Texto %s %s</p><ul><li>um</li><li>dois</li></ul>", marker, name, w.cfg.RedisPrefix),
	}
}

func (m message) with(field string, value any) message {
	changed := message{}
	for k, v := range m {
		changed[k] = v
	}
	changed[field] = value
	return changed
}

func (w *world) publish(messages ...message) {
	w.t.Helper()
	for _, m := range messages {
		body, err := json.Marshal(m)
		w.must(err)
		w.publishBody("article."+m["website"].(string), body)
	}
}

func (w *world) publishBody(key string, body []byte) {
	w.t.Helper()
	w.channel(func(ch *amqp.Channel) error {
		returned := ch.NotifyReturn(make(chan amqp.Return, 1))
		if err := ch.Confirm(false); err != nil {
			return err
		}
		sent, err := ch.PublishWithDeferredConfirm(w.cfg.Topology.Exchange, key, true, false, amqp.Publishing{
			ContentType: "application/json", DeliveryMode: amqp.Persistent, Body: body,
		})
		if err != nil {
			return err
		}
		if !sent.Wait() || len(returned) > 0 {
			return errors.New("RabbitMQ did not take the message")
		}
		return nil
	})
}

// number reads one number from the database.
func (w *world) number(sql string, args ...any) int {
	w.t.Helper()
	var n int
	w.must(w.db.QueryRow(w.t.Context(), sql, args...).Scan(&n))
	return n
}

func (w *world) waitNumber(want int, sql string, args ...any) {
	w.t.Helper()
	w.eventually(func() error {
		if got := w.number(sql, args...); got != want {
			return fmt.Errorf("%s: got %d, want %d", sql, got, want)
		}
		return nil
	})
}

// settled waits until the system has exactly n articles, all of them clean, and until Redis
// and the article storage agree with the database.
func (w *world) settled(n int) {
	w.t.Helper()
	w.eventually(func() error {
		w.hurry()
		if got := w.number(`SELECT count(*) FROM articles`); got != n {
			return fmt.Errorf("%d articles, want %d", got, n)
		}
		if got := w.number(`SELECT count(*) FROM articles WHERE status <> 'clean' OR title IS NULL`); got != 0 {
			return fmt.Errorf("%d articles are not clean", got)
		}
		if got := w.number(`SELECT count(*) FROM cleaning_jobs`); got != 0 {
			return fmt.Errorf("%d cleaning jobs", got)
		}
		return w.compare()
	})
}

// hurry ends the wait of 30 seconds that a job gets when another part is away. A wait up to
// the lease means that a worker has the job, so it stays as it is.
func (w *world) hurry() {
	w.t.Helper()
	_, err := w.db.Exec(w.t.Context(), `
		UPDATE cleaning_jobs SET next_at = now()
		WHERE next_at > now() + $1::interval AND next_at <> 'infinity'`, lease+2*time.Second)
	w.must(err)
}

// finished stops the apps, and checks that no message is left and that all is still correct.
func (w *world) finished(n int, apps ...*instance) {
	w.t.Helper()
	w.settled(n)
	for _, a := range apps {
		a.stop()
	}
	// A repeated message can still wait for its next try at the stop. It goes back to the
	// queue, and the next middleware must be able to finish it.
	for range 3 {
		if w.waiting(w.cfg.Topology.Raw)+w.waiting(w.cfg.Topology.Checks) == 0 {
			break
		}
		next := w.start()
		next.waitReady(200)
		w.eventually(func() error {
			if w.waiting(w.cfg.Topology.Raw)+w.waiting(w.cfg.Topology.Checks) > 0 {
				return errors.New("messages are left")
			}
			return nil
		})
		w.settled(n)
		next.stop()
	}
	for _, name := range []string{w.cfg.Topology.Raw, w.cfg.Topology.Checks} {
		if got := w.waiting(name); got != 0 {
			w.t.Errorf("%d messages are left in %s", got, name)
		}
	}
	if got := w.number(`SELECT count(*) FROM articles`); got != n {
		w.t.Errorf("%d articles after the stop, want %d", got, n)
	}
	if err := w.compare(); err != nil {
		w.t.Errorf("after the stop: %v", err)
	}
}

func (w *world) waiting(name string) (n int) {
	w.t.Helper()
	w.channel(func(ch *amqp.Channel) error {
		q, err := ch.QueueDeclarePassive(name, true, false, false, false, nil)
		n = q.Messages
		return err
	})
	return n
}

// compare checks every key in Redis against the database and the article storage.
func (w *world) compare() error {
	rows, err := w.db.Query(w.t.Context(), `
		SELECT id, sort_at, clubs, clean_text_key, to_jsonb(v) - 'clean_text_key'
		FROM visible_articles v ORDER BY sort_at DESC, id DESC`)
	if err != nil {
		return err
	}
	type row struct {
		ID     int64
		SortAt time.Time
		Clubs  []string
		Key    *string
		Fields map[string]any
	}
	articles, err := pgx.CollectRows(rows, pgx.RowToStructByPos[row])
	if err != nil {
		return err
	}
	feeds := map[string][]redis.Z{}
	want := []string{w.cfg.RedisPrefix + "ready"}
	for _, a := range articles {
		name := fmt.Sprint(w.cfg.RedisPrefix, "article:", a.ID)
		want = append(want, name)
		place := redis.Z{Score: float64(a.SortAt.UnixMilli()), Member: fmt.Sprintf("%019d", a.ID)}
		for _, feed := range append([]string{"feed"}, prefixed("feed:club:", a.Clubs)...) {
			feeds[feed] = append(feeds[feed], place)
		}
		a.Fields["blocks"] = nil
		if a.Key != nil {
			if a.Fields["blocks"], err = w.cleanText(*a.Key); err != nil {
				return err
			}
		}
		got, err := w.card(a.ID)
		if err != nil {
			return err
		}
		if !reflect.DeepEqual(sameTimes(got), sameTimes(a.Fields)) {
			return fmt.Errorf("Redis has %v, the database has %v", got, a.Fields)
		}
	}
	for feed, members := range feeds {
		want = append(want, w.cfg.RedisPrefix+feed)
		got, err := w.redis.ZRevRangeWithScores(w.t.Context(), w.cfg.RedisPrefix+feed, 0, -1).Result()
		if err != nil {
			return err
		}
		if !reflect.DeepEqual(got, members) {
			return fmt.Errorf("%s is %v, want %v", feed, got, members)
		}
	}
	slices.Sort(want)
	if got := w.redisKeys(w.t.Context()); !slices.Equal(got, want) {
		return fmt.Errorf("the keys are %v, want %v", got, want)
	}
	return nil
}

func prefixed(prefix string, names []string) []string {
	out := make([]string, len(names))
	for i, name := range names {
		out[i] = prefix + name
	}
	return out
}

// sameTimes writes all times in one way, because the database has another one than Go.
func sameTimes(fields map[string]any) map[string]any {
	for name, value := range fields {
		text, ok := value.(string)
		if !ok || !strings.HasSuffix(name, "_at") {
			continue
		}
		if at, err := time.Parse(time.RFC3339, text); err == nil {
			fields[name] = at.UTC().Format(time.RFC3339Nano)
		}
	}
	return fields
}

// card reads one article from Redis and checks its format.
func (w *world) card(id int64) (map[string]any, error) {
	body, err := w.redis.Get(w.t.Context(), fmt.Sprint(w.cfg.RedisPrefix, "article:", id)).Bytes()
	if err != nil {
		return nil, fmt.Errorf("article %d in Redis: %w", id, err)
	}
	var card map[string]any
	if err := json.Unmarshal(body, &card); err != nil {
		return nil, err
	}
	return card, matches(w.t, "redis-article.schema.json", card)
}

func (w *world) object(key string) ([]byte, error) {
	out, err := w.storage.GetObject(w.t.Context(), &s3.GetObjectInput{Bucket: &w.cfg.S3Bucket, Key: &key})
	if err != nil {
		return nil, err
	}
	defer func() { _ = out.Body.Close() }()
	return io.ReadAll(out.Body)
}

// cleanText reads a clean text from the article storage and checks its format.
func (w *world) cleanText(key string) (blocks any, err error) {
	body, err := w.object(key)
	if err != nil {
		return nil, err
	}
	var text map[string]any
	if err := json.Unmarshal(body, &text); err != nil {
		return nil, err
	}
	return text["blocks"], matches(w.t, "clean-text.schema.json", text)
}

// live gives the live messages up to now, without "reset", because the time of a fill is
// not fixed.
func (w *world) live() []string {
	w.mu.Lock()
	defer w.mu.Unlock()
	return slices.DeleteFunc(slices.Clone(w.events), func(e string) bool { return strings.HasPrefix(e, "reset") })
}

func (w *world) waitLive(want ...string) {
	w.t.Helper()
	w.eventually(func() error {
		if got := w.live(); !slices.Equal(got, want) {
			return fmt.Errorf("the live messages are %q, want %q", got, want)
		}
		return nil
	})
}

// newOnce checks that no article was new for the users two times.
func (w *world) newOnce() {
	w.t.Helper()
	seen := map[string]bool{}
	for _, e := range w.live() {
		if strings.HasPrefix(e, "new ") && seen[e] {
			w.t.Errorf("the live message %q came twice", e)
		}
		seen[e] = true
	}
}
