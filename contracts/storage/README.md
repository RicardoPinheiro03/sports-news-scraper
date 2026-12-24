# Storage: from the middleware to the PWA backend

Only the middleware writes here. The backend only reads.

## PostgreSQL

- [schema.sql](schema.sql) has the tables and two views. The backend reads `visible_articles`, `article_clubs`, `clubs` and `website_status`.
- [reader.sql](reader.sql) creates the read-only user of the backend, `news_reader`.
- Newest first is `ORDER BY sort_at DESC, id DESC`. For the next page, use `(sort_at, id) < (last sort_at, last id)`.
- For one club, use `EXISTS (SELECT FROM article_clubs ...)`, because it has an index and the column `clubs` of the view has not.
- An `id` never changes its article. But an article can disappear, when it is the same news as another one. Then its address belongs to the other article.

## Article storage (S3)

One bucket, `articles` by default. The columns `raw_text_key` and `clean_text_key` are complete object keys.

| Key | Object |
|---|---|
| `<website>/raw/<hash>` | HTML from the scraper. Untrusted: the backend must never read or show it |
| `<website>/clean/<hash>` | JSON, see [clean-text.schema.json](clean-text.schema.json) |

`<hash>` is the SHA-256 of the object, in small hexadecimal letters. An object never changes and is never deleted for now.

## Redis

| Key | Type | Value |
|---|---|---|
| `news:v1:ready` | string | The time when Redis was last filled. **If it is missing, Redis is not complete: read PostgreSQL** |
| `news:v1:feed` | sorted set | The 500 newest articles |
| `news:v1:feed:club:<club>` | sorted set | The 100 newest articles of one club |
| `news:v1:article:<id>` | string | JSON, see [redis-article.schema.json](redis-article.schema.json) |

- In a sorted set, the member is the `id` with zeros in front, 19 digits in total. The score is `sort_at` in milliseconds since 1970. So `ZREVRANGE` gives the same order as PostgreSQL. In the key of an article, the `id` has no zeros in front.
- The sizes 500 and 100 are settings of the middleware. Older pages come from PostgreSQL.
- A club without news has no key.
- If an article key is missing between two reads, skip the article or read PostgreSQL.

### Live messages

Pub/sub channel `news:v1:events`. The messages are JSON:

| Message | Meaning |
|---|---|
| `{"type":"new","id":42}` | The article can be seen for the first time |
| `{"type":"changed","id":42}` | The title, the text, the address or the clubs changed |
| `{"type":"removed","id":42}` | The same news is already in another article |
| `{"type":"reset"}` | Redis was filled again. Some messages may be lost, so load the list again |

Redis is updated before the message is sent. Pub/sub does not repeat lost messages, so load the list again after a new connection. Ignore a type that you don't know.
