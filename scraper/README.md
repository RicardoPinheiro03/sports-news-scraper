# Scraper

Reads the Benfica news from the newspaper websites. Run all commands in this folder.

## Setup

You need [uv](https://docs.astral.sh/uv/). It installs Python 3.13 if needed.

```bash
uv sync
```

## Use

```bash
uv run sports-news check abola   # one check of the Benfica page
uv run sports-news layout abola  # show where links and text are, to fix the XPath rules
uv run sports-news run abola     # check again every 5 minutes, slower at night
```

The XPath rules are not checked on real pages yet, so the first real check can fail or miss news.

Each new article is one line of JSON in the output. Logs go to the error output.

| Website | Name | State |
|---|---|---|
| A Bola | `abola` | Approved |
| Record | `record` | Approved |
| O Jogo | none | Its `robots.txt` forbids automatic tools |

The scraper sends no request to a website before the owner approves it. The approval is the word
`approved` in `docs/SOURCES.md` and `approved=True` in `src/sports_news/sources.py`.

## Checks

```bash
uv run ruff check .
uv run ruff format --check .
uv run mypy src
uv run pytest
```

Tests never use the network. Their pages are made up.
