# ARCHITECTURE.md

## Overview 

The system is split on 3 major components: scraper, middleware, PWA. 

On the next sections I will describe on a high-level each component and equally, layout the trade-offs, i.e. the decisions on why a component is the way it is.

### Scraper

The goal of the **scraper** is targeted to fetch articles in real-time. The major caveat is the fact that can be rate-limited by the websites and also be blocked from scraping the news articles from each one of the target websites.

#### Overview

The scraper should be a generic Docker container that will include a software that their main goal is to connect to an website and scrape some scoped content. The content should be scoped in order to avoid unecessary requests, e.g. only fetch Portuguese league news.

Python should be the language to use. Data modelation of the language and its libraries makes it perfect for the use-case.

The crwaler to be used should be a simple one but should support XPath.

The software should have parameters for the website to crawl in, the heartbeat — feature that highlights the timing between each request — and maybe a notion of tags. The tags are a way to purposefully fetch the interesting news (lets discuss this in depth).

The news then are kept on a batch and put on a RabbitMQ queue to be delivered on a middleware. This middleware will redirect the messages towards the right spots (lets discuss this)

#### Drawings

First plan, as Ricardo described it:

```text
 settings: website, heartbeat, tags
                |
                v
 +------------------------------+
 |  Scraper (Python, Docker)    |     +-------+     +-----------+
 |  one container per website   |---->| proxy |---->| newspaper |
 |                              |     +-------+     +-----------+
 |  1. fetch only scoped pages  |
 |  2. read them with XPath     |
 |  3. keep news that match tags|
 |  4. collect a batch          |
 +------------------------------+
                |
                v  batch of news
          [ RabbitMQ ] ----> middleware
```

Refined version, which we build:

```text
 settings: website, XPath rules,       club map:
           request pause,              club -> page address
           check interval                    |
                |                            |
                +----------------------------+
                |
                v
 +------------------------------+
 |  Scraper (Python, Docker)    |
 |  one container per website   |
 |                              |
 |  1. check robots.txt         |     +-----------+
 |  2. light check, club pages, |---->| newspaper |
 |     then new free articles   |     +-----------+
 |  3. read them with XPath     |
 |  4. validate, tag = club     |
 +------------------------------+
                |
                v  one message per article
          [ RabbitMQ ] ----> middleware
```

#### How it runs

- Each scraper container is always on. It checks its website, sleeps, and repeats. No other part has to start it.
- The heartbeat has two settings: the check interval (time between two checks) and the request pause (time between two requests in one check).
- Start with a check interval of 5 minutes. A shorter one is wanted, but we decide it later, after we measure how the websites react.
- The scraper keeps the links from the last check in memory. It can then see what is new without asking the database. After a restart this list is empty, and the duplicate check removes the repeated articles.
- If the scraper crashes, Docker restarts it. It saves nothing to disk, so it simply starts a new check.

#### Tags and the club map

- A tag is a club. It comes from the page where the scraper found the article, not from words in the title.
- The club map is a file that is mounted into the container, so a new club needs no new image. The first version has the 18 Primeira Liga clubs.
- The club map lists, for each website, the club and the address of its news page. Apart from the list of latest news, the scraper visits only these pages and the pages of new free articles.
- An article on two club pages, such as a derby, is one article with two tags.
- A page in the map must always have news. If the scraper finds none, it reports an error, because the address or the layout has changed.

#### Rate Limits

The scraper stays far below the limits of each website, so it does not need a proxy.

- **Light check:** at each check, read only the website's list of latest news. Visit a club page only when that list shows something new.
- **Ask for changes only:** use `ETag` and `Last-Modified` when the website supports them.
- **Flexible heartbeat:** check less often at night. After a "too many requests" answer (429), wait and check less often, then return slowly to the normal speed.
- **Blocked:** stop checking this website and try one request per day. The other scrapers continue, and the PWA shows the saved news with the time of the last update.

#### Alternative source

- If a newspaper's own website does not work, its news can come from SAPO, which has content from A Bola, Record and O Jogo.
- SAPO is one more website with its own scraper container and settings. It is not a special case in the code.
- Each article keeps two names: the newspaper that wrote it and the website where we found it.
- The same article has a different address on SAPO. So the duplicate check must also compare the newspaper and the title, not only the address.
- Not checked yet: if SAPO's `robots.txt` allows our scraper, how complete its news is, and how late it arrives.

### Middleware

Middleware should be a pseudo-backend/scheduler/orchestrator that should receive a batch of news articles and feed them to the data normalizer (Scala app).

Middleware should also redirect the cleaned out messages to either Redis or a database (could be a bottleneck).

Should be a Go application for performance.

#### Duplicates

The middleware removes duplicates. The scraper and the normalizer do not.

- **Same link:** skip it before the normalizer. If it comes from another club page, add that club as a tag. If the article changed, replace it and clean it again.
- **Same news from SAPO:** after the normalizer, compare the newspaper and the clean title with recent news. If they match, keep one article, with the link to the newspaper's own site when we have it.

#### Middleware drawings

First plan, as Ricardo described it:

```text
              [ RabbitMQ ]
                   |  batch of news
                   v
           +---------------+   raw news    +--------------------+
           |  Middleware   |-------------->|  Normalizer        |
           |  (Go)         |<--------------|  (Scala)           |
           +---------------+  clean news   +--------------------+
              |         |                            |
              v         v                            | or directly
         [ Redis ]  [ PostgreSQL ] <-----------------+
              |         |
              +----+----+
                   v
                 [ PWA ]
```

Refined version, which we build:

```text
 scrapers
    |
    v
 [ RabbitMQ: raw ] ----> [ RabbitMQ: failed ]
    |                      unreadable messages
    v
 +---------------------------+
 |  Middleware (Go)          |                +--------------+
 |                           |   gRPC call    |  Normalizer  |
 |  1. skip known links      |--------------->|  (Scala)     |
 |  2. save the raw news     |                |  cleans text |
 |  3. call the normalizer   |<---------------|  only        |
 |  4. check for the same    |   clean news   +--------------+
 |     news from SAPO        |
 |  5. save the clean news   |
 +---------------------------+
    |                 |               |
    | 1. text         | 2. row        | 3. copy
    v                 v               v
 [ article ]     [ PostgreSQL ]    [ Redis ]
 [ storage ]     [ + pointers ]       |
    |                 |               |
    +-----------------+---------------+
                      v
               [ PWA backend ]
```

#### How the middleware calls the normalizer

- They use gRPC. One shared `.proto` file describes the messages for Go and Scala.
- The middleware saves the raw text in the article storage, and the row in PostgreSQL, before the call. If the normalizer is down, no news is lost.
- Every call has a time limit. After a failed call, the news stays marked as "not cleaned", and the middleware tries again later.
- RabbitMQ is only between the scrapers and the middleware.

#### Normalizer

Scala application that takes in the messages from the middleware, cleans the data, this is, cleans out the bad accents or re-adds them on the right spots, cleans out bad context (like an ad on the middle of the article) and adds it to the database/gives it back to the middleware.

The goal is to show the title and the article as they are on the newspaper's website: the same words, in the same order, with the same paragraphs, subheadings and quotes. The normalizer removes only what is not part of the article. It never rewrites or shortens the text.

What it cleans:

- **Title and content:** wrong accents, HTML codes, extra spaces and hidden characters.
- **Content only:** ads, "read also" links and other parts that are not the article.
- Accents: first read the page with its correct encoding. If a letter is already lost, do not guess it. Keep the raw text and report it.
- A premium article has only a title. Its content is empty, and this is not an error.
- The clean text is a list of simple parts (paragraph, subheading, quote, list), never HTML. This keeps the look of the article and blocks hidden scripts. See `SECURITY.md`.
- If a free article has no content after cleaning, report an error. The page layout has probably changed.

#### Redis

Serves as a cache. Users should access Redis in order to not fustigate the database.

- Only the middleware writes to Redis. It saves the text and the row first, then updates Redis.
- Redis holds the newest articles for each club, with their clean text.
- After each update, the middleware sends a "new article" message through Redis. The PWA backend uses it to show news without a refresh.
- If Redis loses its data, the middleware fills it again from PostgreSQL and the article storage. While Redis is empty, the PWA backend reads from them directly.

#### Database

Should be a intersection between the middleware and the PWA. Should hold the data about everything news articles, either raw or cleaned. PostgreSQL.

PostgreSQL has one row per article: source, link, title, tags, times, and pointers to the text. It does not hold the text itself.

#### Article storage

The article text is kept in an S3-like storage (object storage), not in PostgreSQL.

```text
 articles/
   abola/
     raw/<hash>
     clean/<hash>
   record/
     raw/<hash>
     clean/<hash>
```

- Each website has its own folder, SAPO too, with one object per article text.
- The hash is made from the text. The row in PostgreSQL has two columns, `raw_text_key` and `clean_text_key`, which point to the objects.
- The same text always gives the same hash. A new raw hash means that the newspaper changed the article.
- Order: save the object first, then the row. A row then never points to a missing text.
- "Raw" is only the article part of the page, not the full page. No images. It lets us clean an article again without a new request to the newspaper.
- Nothing is deleted from the article storage for now, raw or clean. The retention policy is a later decision.
- The storage tool is Garage. It is small and can run in one container. MinIO, the usual choice, has had no updates since its archive in February 2026.
- A premium article has a title and a link. Its two pointers are empty.
- Search in PostgreSQL works on titles, source, tags and dates. Search inside the article text needs an extra index, which is a later decision.
- The storage is private. Only the middleware writes to it, and only the PWA backend reads from it for users.

### PWA

Backend and frontend. Should use the "good" database or Redis, in case of not forcing the user to request constantly to the database.

#### PWA drawings

First plan, as Ricardo described it:

```text
 [ Redis ]    [ PostgreSQL ]
     |              |
     +------+-------+
            v
     +-------------+
     | PWA backend |
     +-------------+
            |
            v
     +--------------+
     | PWA frontend |
     +--------------+
```

Refined version, which we build:

```text
 [ Redis ]          [ PostgreSQL ] ---> [ article ]
  newest news,       older news,        [ storage ]
  "new article"      title search        older text
     |                    |                  |
     | first              | if not in Redis  |
     +----------+---------+------------------+
                v
     +----------------------+
     | PWA backend          |
     | (Java, Spring Boot)  |
     | read only, private   |
     +----------------------+
         |              |
         | news list,   | "new article"
         | article      | live message
         v              v
     +----------------------+
     | PWA frontend (React) |
     | phone and computer   |
     +----------------------+
         |              |
         v              v
     free article:   premium article:
     read in app     open newspaper site
```

- The frontend talks only to the backend, never to Redis, PostgreSQL or the article storage.
- The backend uses Java with Spring Boot. The frontend uses React.
- The backend only reads. It never changes the news.
- The middleware owns the database tables and the format of the data in Redis. Go and Spring Boot share no code, so this format is written down once and tested on both sides.

#### Ready for an Android app

The PWA is the first client of the backend. An Android app will be the second one and will use the same API.

- The backend sends data (JSON), never finished pages. Each client decides how to show it.
- The API has a version in its address, such as `/api/v1`. A new version does not break an app that is already installed.
- The API is described in one OpenAPI file. The code that calls the API can be generated from it, for the PWA and for Android.
- Rules such as "a premium article opens on the newspaper's site" are in the backend, so both clients act the same.
- Sign-in must work for both a browser and an app. See "Sign-in" below. The rules for XSS and CSRF are in `SECURITY.md`.
- Live messages work while the app is open. Notifications for a closed app are a later feature.

#### Sign-in

Keycloak manages the accounts, the sign-in and the 2FA. Our own apps never see or store a password.

```text
                 +----------------------------+
                 | Keycloak                   |
  Google ------->|  a) Google account         |
                 |  b) username and password  |
                 |  then always: 2FA code     |
                 +----------------------------+
                    |                    |
                    | sign-in result     | token
                    v                    v
              [ PWA backend ] <---- [ Android app, later ]
                    |
                    | secure cookie
                    v
              [ PWA frontend ]
```

- An account uses Google or a username and password, never both. Keycloak does not connect the two, even when the email is the same.
- Every sign-in needs a 2FA code from an authenticator app, also after Google.
- The PWA sends the user to the Keycloak page to sign in. The backend finishes the sign-in and gives the browser a cookie. The token stays in the backend.
- The Android app uses the same Keycloak and the same accounts, and sends a token to the API.
- Keycloak keeps its data in its own database, on the same PostgreSQL server. The middleware can't read it.
- Only the owner adds accounts, in Keycloak. There is no sign-up page, and an unknown Google account can't get in.

## Repository layout

One repository, with one folder per app. A folder is created when its first task starts.

```text
 scraper/      Python
 middleware/   Go
 normalizer/   Scala
 backend/      Java, Spring Boot
 frontend/     React
 contracts/    message formats that the apps share (RabbitMQ, gRPC, API)
 deploy/       Docker Compose for all parts, and the end-to-end tests
```

## Data model

All tables are in PostgreSQL. The article text is in the article storage. The exact tables, the JSON formats and the Redis keys are in `contracts/storage/`.

```text
 clubs ----< article_clubs >---- articles ----< article_links
                                     |
                                     +--> article storage (raw, clean)

 checks (one row per check of a website)
```

`articles`: one row per article.

| Field | Type | Notes |
|---|---|---|
| `id` | number | Our own number |
| `newspaper` | text | Who wrote it, for example A Bola |
| `title_raw` | text | As the scraper read it |
| `title` | text or null | Clean title. Null when it is not cleaned yet |
| `section` | text or null | For example, football |
| `is_premium` | true, false or null | Null when the website does not show it |
| `status` | text | `raw`, `clean` or `failed` |
| `raw_text_key` | text or null | Pointer to the raw text. Null for a premium article |
| `clean_text_key` | text or null | Pointer to the clean text. Null for a premium article, or when it is not cleaned yet |
| `published_at` | UTC time or null | Null when the website has no time |
| `first_seen_at` | UTC time | Set once |
| `updated_at` | UTC time | When the title or the text last changed |

`article_links`: one row per address. The same article can have two, on the newspaper's website and on SAPO.

| Field | Type | Notes |
|---|---|---|
| `url` | text | Clean address, unique. This is the "same link" check |
| `website` | text | Where we found it |
| `article_id` | number | The article |

`clubs` has the name of each club. `article_clubs` connects articles and clubs, so a derby can have two.

`checks`: website, start, end, found, new, failed, error message. The scraper sends this report through RabbitMQ after each check, and the middleware saves it. The PWA uses it to show "last updated at".

When a newspaper changes an article, we keep only the newest version:

- The scraper reads an article again only when the website's list shows a new title or a new time.
- The new text replaces the old text, and `updated_at` changes. `first_seen_at` stays the same.
- If the raw hash is the same as before, nothing else happens.
- The row points only to the new text, and the PWA shows only that. The old text stays in the article storage until we decide the retention policy.

Clean address: the `www` host in small letters, no fragment, no slash at the end, no tracking parameters (`utm_*`, `fbclid`, `gclid`, `ref`).

## Failure rules

The main idea: one broken part must not lose news or stop the other parts.

**Scraper and website**

- Wait at most 10 seconds for an answer.
- Try again at most 3 times after a timeout or a server error (5xx), and wait longer each time.
- "Too many requests" (429): wait as long as the website asks (`Retry-After`), then check less often.
- Blocked (401, 403 or a CAPTCHA): stop checking this website for 24 hours, then send one request. If it is still blocked, wait 24 hours again. Do not try to get around the block.
- `robots.txt` can't be read: skip this check and try again at the next one.
- A page has no news, or a free article has no text: report an error. The layout has probably changed.
- Two pages in a row do not answer: stop this check, and check less often.
- One page keeps failing: after 3 tries, wait 24 hours before the next one. After 3 tries without an answer, wait 1 hour. The other pages continue. If more club pages fail than work, only check less often. To know this, read some other club pages too.
- One page is blocked two times, but the others work: continue with the others, and try this one again after 7 days.

**Our own parts**

| What stops | What happens | What the user sees |
|---|---|---|
| One scraper | Docker restarts it. The others continue | Older news from that website, with "last updated at" |
| RabbitMQ | Scrapers wait and send again later. Its messages are saved on disk | No new news for some time |
| Middleware | Messages wait in RabbitMQ | No new news for some time |
| Normalizer | News stays "not cleaned". The middleware tries again later | New news appears late |
| Article storage or PostgreSQL | The middleware does not confirm the message, so it stays in RabbitMQ | Recent news from Redis. Older news shows an error |
| Redis | The PWA backend reads from PostgreSQL and the article storage. The middleware fills Redis again | A slower app, without live news |
| Keycloak | Users who are signed in continue until their session ends | Nobody new can sign in |

- A message that can't be read goes to the "failed" queue, so it does not block the others.
- News that can't be cleaned after 5 tries gets the status `failed` and is reported.
- The same message can arrive twice. The duplicate check makes this safe.
- PostgreSQL and the article storage need backups. Redis does not.

**No news is lost between two steps**

- The scraper marks a link as seen only after RabbitMQ confirms the message. If sending fails, the next check sends it again.
- After a restart, the scraper reads the list of latest news and all club pages once, to find what it missed.
- The middleware confirms a message to RabbitMQ only after the text and the row are saved.
- If the middleware stops after saving but before it updates Redis, it repairs Redis at the next start.
- Two copies of one article can't be saved at the same moment, because the address is unique in the database.

**Restarts and Kubernetes**

The owner wants to run the system on a Kubernetes cluster later. Kubernetes can then restart a stopped app or start a new pod. Before that, Docker restarts the containers.

A restart brings an app back, but it does not bring back lost messages. So the rules above stay necessary. To make the move easy, every app follows these rules from the start:

- It keeps nothing important in the container. A new pod can take over at any time.
- It reads its settings and secrets from environment variables.
- It has a health check, so that Docker or Kubernetes knows when to restart it.
- When it is asked to stop, it finishes or gives back its current message first.
- Each website has exactly one scraper pod. Two pods would send twice as many requests.
- The middleware, the normalizer and the PWA backend can have more than one pod.

**How we prove it**

- Each row in the table above has a test: stop that part, start it again, and check that no news is lost or saved twice.

**On hold:** observability (alerts, a status page, dashboards). Until then, errors go to the logs and to the `checks` table.

## Decisions

| ID | Decision | Reason | Change it when |
|---|---|---|---|
| D1 | Build all parts from the start | The owner wants to learn each tool, and to have a real product | One part blocks the others for too long |
| D2 | Scraper in Python with `uv`, `httpx` and `lxml` | Good for data work, and `lxml` supports XPath | A website needs JavaScript |
| D3 | One always-on scraper container per website | One broken website does not stop the others | No plan to change |
| D4 | One light check every 5 minutes, no proxy | Close to real time, and gentle to the websites | We have measured how the websites react. A shorter time is wanted |
| D5 | SAPO as the backup source | It has news from the same newspapers | Its `robots.txt` does not allow our scraper |
| D6 | RabbitMQ between the scrapers and the middleware | News waits there when the middleware stops | No plan to change |
| D7 | Middleware in Go. It removes duplicates and is the only writer | One place decides what is saved | No plan to change |
| D8 | Normalizer in Scala, called with gRPC | It only cleans text and needs no database | Calls become a bottleneck |
| D9 | PostgreSQL for the articles, S3-like storage (Garage) for the text | Small rows, and a pointer to each text | Search inside the text is needed |
| D10 | Redis for recent news and live messages | Fast reads, and news without a refresh | No plan to change |
| D11 | Full text of free articles, titles only for premium. No images | The owner wants to read free articles in the app | The legal check says otherwise |
| D12 | Keep only the newest version of an article | Shows the article as it is on the newspaper's website | Old versions are needed |
| D13 | PWA backend in Java with Spring Boot, frontend in React | One versioned API for the PWA and a later Android app | No plan to change |
| D14 | Keycloak with Google or password, always 2FA, no sign-up | Our code never handles passwords | The app becomes public |
| D15 | Docker now, Kubernetes later | Restarts and new pods without manual work | No plan to change |

Still open: the retention policy for the article text, a check interval under 5 minutes, and where the Kubernetes cluster runs.
