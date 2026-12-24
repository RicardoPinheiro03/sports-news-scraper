# Middleware

Receives the news from the scrapers, removes duplicates, lets the normalizer clean the text, and saves everything. Run all commands in this folder.

## How it works

```text
 [ RabbitMQ ] ---> 1. save ---> 2. clean ---> 3. publish ---> [ Redis ]
                      |             |
                      |             +---> normalizer (gRPC)
                      v             v
          [ article storage ] and [ PostgreSQL ]
```

1. **Save:** the text goes to the article storage, then the row to PostgreSQL. Only then is the message confirmed. A message that can't be read goes to the queue `failed`.
2. **Clean:** the normalizer cleans the title and the text. If it is away, the article waits. The same news from SAPO becomes one article.
3. **Publish:** Redis gets the newest articles, and a live message tells the PWA backend about them.

The steps do not wait for each other. PostgreSQL has the list of articles to clean, in the table `cleaning_jobs`, so nothing is forgotten after a restart, and more than one copy of the program can run.

If one part stops, no news is lost. Redis is filled again from the other two. The rules are in [ARCHITECTURE.md](../ARCHITECTURE.md), and the formats are in [contracts/](../contracts/).

## Duplicates

| Case | What happens |
|---|---|
| Same address, nothing new | Nothing |
| Same address, new club | The club is added |
| Same address, new title, text or premium mark | The new version replaces the old one and is cleaned. Until then, users see the old version. If the new one is not free, its old text is hidden at once |
| Same newspaper and title, at most 72 hours apart, on two different websites | The two articles become one. The version and the address of the newspaper's own website win over SAPO |

## Settings

All settings are environment variables. The first seven are required.

| Name | Default | Notes |
|---|---|---|
| `RABBITMQ_URL` | | `amqp://user:password@host:5672/` |
| `DATABASE_URL` | | `postgres://user:password@host:5432/name` |
| `REDIS_URL` | | `redis://host:6379/0` |
| `NORMALIZER_ADDR` | | `host:port` of the gRPC server |
| `S3_ENDPOINT` | | `http://host:3900`. The bucket must already exist |
| `S3_ACCESS_KEY` | | |
| `S3_SECRET_KEY` | | |
| `S3_REGION` | `garage` | |
| `S3_BUCKET` | `articles` | |
| `HTTP_ADDR` | `:8080` | For the health checks |
| `LOG_LEVEL` | `info` | `debug`, `info`, `warn` or `error` |
| `INGEST_WORKERS` | `4` | Messages at the same time |
| `CLEAN_WORKERS` | `4` | Articles at the normalizer at the same time |
| `CLEAN_ATTEMPTS` | `5` | Then the article is `failed` |
| `NORMALIZER_TIMEOUT` | `10s` | For one call, at most `45s` |
| `FEED_SIZE` | `500` | Newest articles in Redis |
| `CLUB_FEED_SIZE` | `100` | Newest articles of one club in Redis |

## Commands

| Command | What it does |
|---|---|
| `middleware` or `middleware run` | Runs until it is stopped. Creates the tables at the start |
| `middleware health` | Asks the running program if it is alive. Docker uses this |
| `middleware retry-failed` | Gives all articles with the status `failed` a new try |

The program answers on two addresses: `/healthz` (it is alive) and `/readyz` (PostgreSQL and RabbitMQ answer too).

## Docker

```bash
docker build -t middleware .
docker run --env-file .env --stop-timeout 30 middleware
```

The image has only the program, and does not run as root. The settings are in the file `.env`, which Git ignores. A stop can take up to 25 seconds, because running work is finished first. Docker waits only 10 seconds by default, so keep `--stop-timeout 30`.

## Checks

You need Go, Docker and [golangci-lint](https://golangci-lint.run/). The tests use real services with made-up news.

```bash
docker compose -f compose.test.yaml up -d --wait
go vet ./...
golangci-lint run
go test -race ./...
docker compose -f compose.test.yaml down
```

## Try it by hand

Start the services as above. Then start the middleware:

```bash
export RABBITMQ_URL=amqp://guest:guest@127.0.0.1:55672/
export DATABASE_URL=postgres://test:test@127.0.0.1:55432/test
export REDIS_URL=redis://127.0.0.1:56379
export S3_ENDPOINT=http://127.0.0.1:53900
export S3_ACCESS_KEY=GK000000000000000000000001
export S3_SECRET_KEY=0000000000000000000000000000000000000000000000000000000000000001
export NORMALIZER_ADDR=127.0.0.1:50051
go run ./cmd/middleware
```

In a second terminal, send a made-up article. This needs [uv](https://docs.astral.sh/uv/):

```bash
uv run --no-project --with "pika<2" python - <<'EOF'
import json, pika
article = {
    "newspaper": "A Bola", "website": "abola", "url": "https://www.abola.pt/example-1",
    "title_raw": "Made-up title", "tags": ["benfica"], "is_premium": False,
    "seen_at": "2026-01-01T12:00:00Z", "content_raw": "<p>Made-up text.</p>",
}
connection = pika.BlockingConnection(pika.URLParameters("amqp://guest:guest@127.0.0.1:55672/"))
connection.channel().basic_publish(
    "news", "article.abola", json.dumps(article),
    pika.BasicProperties(content_type="application/json", delivery_mode=2),
)
connection.close()
EOF
docker compose -f compose.test.yaml exec postgres \
  psql -U test -c "SELECT id, status, title_raw, raw_text_key FROM articles"
```

The status stays `raw` until a normalizer runs at `NORMALIZER_ADDR`.

## Good to know

- The tests use a small stand-in for the normalizer, in `internal/fakenormalizer`. The real one is the app in [normalizer/](../normalizer/README.md).
- The names and passwords in `compose.test.yaml` are only for tests.
- An article that crashes the normalizer is tried again every 30 seconds without end, because a normalizer that is away does not count as a try.
- The names of the 18 Primeira Liga clubs are in the first migration. Another club gets its tag as its name.

## Code

All packages are in `internal/`.

| Package | Job |
|---|---|
| `app` | Starts, joins and stops all parts |
| `config`, `health` | Settings, `/healthz` and `/readyz` |
| `queue` | Reads RabbitMQ, and confirms a message after it is saved |
| `message` | Checks each message |
| `ingest` | Step 1: saves the text and the row |
| `cleaner`, `normalizer` | Step 2: takes the waiting articles and calls the normalizer |
| `publish`, `cache` | Step 3: writes to Redis, and fills it again |
| `store` | PostgreSQL: tables, duplicates and waiting articles |
| `textstore` | The article storage |

To change a table, add a new file in `internal/store/migrations/`, and never change an old one. Change [schema.sql](../contracts/storage/schema.sql) too: a test compares the two.

## Change the gRPC format

The code in `internal/normalizerpb` is generated from `../contracts/normalizer`. After a change there, run `./generate.sh`. It needs Go and Python.
