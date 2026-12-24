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

## How it works

```text
 club map ---> 1. latest news ---> 2. club pages ---> 3. new articles ---> [ RabbitMQ ]
               every 5 minutes     only when 1        title, and the
                                   shows news         text if it is free
```

- There is one container for each website. Never run two for the same website, because that sends twice as many requests.
- The tag of an article is the club whose page shows it. An article on two club pages is one article with two tags.
- The scraper keeps what it has already sent only in memory. After a restart it reads all club pages and sends their articles again, and the middleware removes the duplicates.
- An article counts as sent only after RabbitMQ confirms it.
- Text is kept only when the page clearly says that the article is free.

### Rules for the websites

| Case | What the scraper does |
|---|---|
| Every request | Obeys `robots.txt`, waits at least 5 seconds after the last one, and says who it is in the User-Agent |
| Every check | At least 5 minutes after the last one. Three times slower from 00:00 to 07:00 in Lisbon |
| Timeout, lost connection or 5xx | Tries at most 3 more times, and waits longer each time |
| 429, too many requests | Waits as long as the website asks, then checks less often, at most 1 hour apart in the day |
| 401, 403 or a CAPTCHA | Stops for 24 hours. It never tries to get around a block |
| A page without articles | Reports an error, because the layout has probably changed |

All rules are in "Failure rules" in [ARCHITECTURE.md](../ARCHITECTURE.md).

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
JSON. With it, the articles go to RabbitMQ. The [middleware](../middleware/README.md) creates the
queue at its first start: before that, no article can be delivered. Logs go to the error output.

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

- This file starts only the scrapers and RabbitMQ, not the middleware. Without its queue, an article
  is not lost: the scraper tries to send it again later.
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

## Code

All files are in `src/sports_news/`.

| File | Job |
|---|---|
| `cli.py` | The commands |
| `scraper.py` | The check: what to read, when, and what to do after a failure |
| `fetcher.py`, `robots.py` | Requests: pauses, retries, `robots.txt` and allowed hosts |
| `sources.py` | The websites, with their XPath rules |
| `parser.py`, `urls.py` | Read a page, and clean an address |
| `clubs.py` | Reads the club map |
| `memory.py` | What was sent, and which pages must wait |
| `models.py` | The messages. Their format is in [contracts](../contracts/README.md) |
| `rabbit.py`, `publisher.py` | Send to RabbitMQ, or print |
| `health.py` | The health check |
| `layout.py` | Describes a page, for the command `layout` |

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

The workflow "Live check" on GitHub reads the real club pages and counts their articles. It runs only
when someone starts it.

## Not ready yet

- A full check of the real websites, from the page to RabbitMQ. Only the club pages were read for real.
- SAPO, the backup source.
