# Scraper

Reads the news of the 18 Primeira Liga clubs from the newspapers A Bola and Record.
Run all commands in this folder.

| Website | Name | State |
|---|---|---|
| A Bola | `abola` | Approved |
| Record | `record` | Approved |
| O Jogo | none | Its `robots.txt` forbids automatic tools |

The scraper sends no request to a website before the owner approves it. The approval is the word
`approved` in `docs/SOURCES.md` and `approved=True` in `src/sports_news/sources.py`.

## Setup

You need [uv](https://docs.astral.sh/uv/). It installs Python 3.13 if needed.

```bash
uv sync
```

## Commands

```bash
uv run sports-news check abola   # one check of the website
uv run sports-news run abola     # check again every 5 minutes, slower at night
uv run sports-news pages abola   # count the articles on each club page
uv run sports-news layout abola  # show where links and text are, to fix the XPath rules
uv run python -m sports_news.health  # exit code 0 if the running scraper is fine, else 1
```

Without `SPORTS_NEWS_RABBITMQ_URL`, `sports-news check` prints each new article as one line of
JSON. With it, the articles go to RabbitMQ, which needs a queue from the middleware: until that
exists, no article can be delivered. Logs go to the error output.

The first check takes a long time, maybe more than 30 minutes. The scraper reads every new article
and waits at least 5 seconds between two requests.

## Clubs

`config/clubs.toml` lists, for each website, the name of each club and the address of its news page.
To add a club, add one line for each website:

```toml
[abola]
my-club = "https://www.abola.pt/futebol/my-club-123"
```

Use the same name on every website, because it is the tag of the article. Then test the pages with
`uv run sports-news pages abola`. A running scraper reads the file again at each check.

## Docker

Copy `.env.example` to `.env` and set a password. Then:

```bash
docker compose up -d --build   # RabbitMQ and one scraper for each website
docker compose ps              # state and health
docker compose logs -f abola
docker compose down            # stop, and keep the messages of RabbitMQ
```

- The scrapers start when RabbitMQ is healthy. Until the middleware declares its queues, they
  can't deliver articles.
- No port is open to other computers.
- RabbitMQ saves the user and the password at its first start. A later change in `.env` does not
  change them.
- Docker restarts a scraper that stops. It only marks an unhealthy one, and does not restart it.

## Settings

| Environment variable | Meaning | Default |
|---|---|---|
| `SPORTS_NEWS_CLUBS` | The club map file | `config/clubs.toml`, in Docker `/config/clubs.toml` |
| `SPORTS_NEWS_RABBITMQ_URL` | Address of RabbitMQ, with user and password | None: print JSON lines |
| `SPORTS_NEWS_HEALTH_FILE` | File that `run` writes and the health check reads | `/tmp/sports-news-health` |

## Checks

```bash
uv run ruff check .
uv run ruff format --check .
uv run mypy src
uv run pytest
```

Tests never use a newspaper website. Their pages are made up.

The container tests need Docker:

```bash
docker build -t sports-news-scraper . && uv run pytest -m container
```
