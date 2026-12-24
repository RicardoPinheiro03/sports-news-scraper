# sports-news-scraper

Collects news from Portuguese sports newspapers and shows it in one app. It is a personal project, for learning and for daily use.

**Status:** in development. The first part, the [scraper](scraper/README.md) for Benfica news, can be tried from the command line.

## How it works

```text
newspapers -> scraper -> middleware -> storage -> web app
                          |      ^
                          v      |
                         normalizer
```

| Part | Job | Built with |
|---|---|---|
| Scraper | Reads the newspaper websites | Python |
| Middleware | Removes duplicates and saves the news | Go |
| Normalizer | Cleans titles and text | Scala |
| Web app (PWA) | Shows the news | Java (Spring Boot) and React |

RabbitMQ carries the news from the scraper to the middleware. PostgreSQL, Redis and an S3-like storage keep it.

## Documents

- [scraper/README.md](scraper/README.md): setup and use of the scraper
- [PRODUCT.md](PRODUCT.md): goals and scope
- [ARCHITECTURE.md](ARCHITECTURE.md): design and decisions
- [ROADMAP.md](ROADMAP.md): tasks and progress
- [docs/SOURCES.md](docs/SOURCES.md): which websites may be used, and how
- [SECURITY.md](SECURITY.md): security rules
- [AGENTS.md](AGENTS.md): rules for AI agents that work in this repo
