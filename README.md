# sports-news-scraper

Collects news from Portuguese sports newspapers and shows it in one app. It is a personal project, for learning and for daily use.

**Status:** in development. The first version of every part is on `main`. It covers the 18 Primeira Liga clubs, from A Bola and Record. It has not run with live news from start to end yet.

## How it works

```text
newspapers -> scraper -> middleware -> storage -> web app
                          |      ^
                          v      |
                         normalizer
```

| Part | Job | Built with |
|---|---|---|
| [Scraper](scraper/README.md) | Reads the newspaper websites | Python |
| [Middleware](middleware/README.md) | Removes duplicates and saves the news | Go |
| [Normalizer](normalizer/README.md) | Cleans titles and text | Scala |
| [Backend](backend/README.md) of the web app | Gives the news as JSON, and does the sign-in | Java (Spring Boot) |
| [Frontend](frontend/README.md) of the web app | Shows the news | React |

The formats that the parts share are in [contracts](contracts/README.md).

RabbitMQ carries the news from the scraper to the middleware. PostgreSQL, Redis and an S3-like storage keep it.

## Documents

- [PRODUCT.md](PRODUCT.md): goals and scope
- [ARCHITECTURE.md](ARCHITECTURE.md): design and decisions
- [ROADMAP.md](ROADMAP.md): tasks and progress
- [deploy](deploy/README.md): how to run everything together
- [features](features/README.md): features of each part
- [docs/SOURCES.md](docs/SOURCES.md): which websites may be used, and how
- [SECURITY.md](SECURITY.md): security rules
- [AGENTS.md](AGENTS.md): rules for AI agents that work in this repo
