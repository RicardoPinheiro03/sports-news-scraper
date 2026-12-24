# ARCHITECTURE.md

Status: proposed. No code exists yet.

## Flow

```text
scheduler -> CLI -> pipeline -> fetcher -> site
                       |
                       +-> source adapter -> validate -> deduplicate -> SQLite
```

One process, one run, then exit. The scheduler is outside the application.

## Layout

```text
src/sports_news/
  cli.py          commands: collect, list
  pipeline.py     runs sources, counts results, isolates failures
  models.py       Article, RunResult
  errors.py       project exceptions
  fetcher.py      HTTP client, timeout, retry, rate limit, robots.txt
  storage.py      ArticleRepository protocol and SQLite version
  sources/
    base.py       Source protocol
    registry.py   list of sources and their approval state
    <name>.py     one adapter per newspaper
tests/
  fixtures/<name>/
```

## Module rules

- An adapter lists the addresses to read and turns raw content into `Article` objects. It does no network or database work.
- Only `fetcher.py` sends HTTP requests.
- Only `storage.py` contains SQL.
- `pipeline.py` does not know the details of any newspaper.

## Data model

`Article`

| Field | Type | Notes |
|---|---|---|
| `source` | text | Adapter name |
| `url` | text | Canonical URL, unique |
| `title` | text | Original Portuguese text |
| `section` | text or null | For example, football |
| `is_premium` | true, false or null | Null when the source does not show it |
| `published_at` | UTC time or null | Null when the source has no time |
| `first_seen_at` | UTC time | Set once |
| `last_seen_at` | UTC time | Updated on each run |

Canonical URL: lowercase host, no fragment, no tracking parameters (`utm_*`, `fbclid`, `gclid`).

Save with an upsert on `url`. If the title changed, update it and keep `first_seen_at`.

`RunResult`: source, start, end, found, new, failed, error message.

## Failure rules

- Timeout: 10 seconds.
- Retry at most 3 times on timeouts, 429 and 5xx, with exponential backoff. Obey `Retry-After`.
- On 401, 403 or a CAPTCHA: stop this source. Do not retry.
- If robots.txt cannot be read: skip this source.
- One failed source does not stop the others.
- Exit code 0 when all sources pass, 1 when any source fails.

## Decisions

| ID | Decision | Reason | Change it when |
|---|---|---|---|
| D1 | Python with `uv` | Matches the owner's skills and the repo `.gitignore` | No plan to change |
| D2 | `httpx` and `selectolax` | Small and enough for static pages | A source needs JavaScript |
| D3 | SQLite | One writer and small data | Several writers, or a hosted API |
| D4 | No queue | A few hundred rows per run do not load a database | Measured write delays or many workers |
| D5 | No Redis cache | There are no web clients to serve | A public API has measured slow reads |
| D6 | External scheduler | The app stays simple and easy to test | Runs must react to events |
| D7 | Metadata only | Lower copyright risk and less data | The owner gets permission |
| D8 | Command line first, then a PWA, then an Android app | Prove that collecting works before building screens | Version 1 runs for seven days without manual repair |
