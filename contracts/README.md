# Contracts

The message formats that the apps share. Only the build orchestrator changes them.

## Scraper to middleware (RabbitMQ)

| What | Value |
|---|---|
| Exchange | `news`, type `topic`, durable |
| Routing key of an article | `article.<website>`, for example `article.abola` |
| Routing key of a check report | `check.<website>`, for example `check.record` |
| Body | JSON in UTF-8, one article or one report per message |
| Properties | `content_type` is `application/json`, and `delivery_mode` is 2, so that RabbitMQ saves the message on disk |

| Message | Format |
|---|---|
| Article | [article.schema.json](article.schema.json) |
| Check report | [check.schema.json](check.schema.json) |

**Who creates what**

- Both apps declare the exchange `news`, with the same settings.
- The middleware declares its own queues and connects them to the exchange: `raw` for `article.*`, and `checks` for `check.*`. It also declares the queue `failed` for messages that it can't read.
- The scraper does not know the queues. If no queue receives an article, the scraper keeps the link as "not sent" and tries again at the next check.

**What the middleware can expect**

- The same article can arrive more than once: after a delivery problem, a restart of the scraper, a new title, or when it appears on the page of another club. `url` is already a clean address, so use it to find duplicates.
- `tags` has the names of all clubs on whose pages the article was found up to now. After a restart of the scraper it can have fewer clubs than before, so add the new tags to the old ones.
- `content_raw` is HTML from the newspaper. It is untrusted, so never show it before the normalizer cleans it. It is null when `is_premium` is true or null.
- All times are in UTC. `published_at` is null when the website does not show it.
- New fields can be added later, so ignore a field that you don't know.
