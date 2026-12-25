# Backend

The API that gives the news to the PWA and, later, to the Android app. It only reads. Run all commands in this folder.

## How it works

```text
 [ Redis ]   [ PostgreSQL ]   [ article storage ]        [ Keycloak ]
     | first       | if not in Redis  | text                  | sign-in
     +-------------+------------------+                       |
                   v                                          v
             +------------------------------------------------------+
             |  Backend: /api/v1, live news, sign-in, sessions      |---> [ session Redis ]
             +------------------------------------------------------+
                   |
                   v  JSON
        [ PWA ]  and later  [ Android app ]
```

- The API is described in [openapi.yaml](../contracts/api/openapi.yaml), and the data that it reads in [contracts/storage](../contracts/storage/).
- The browser signs in with a cookie. An app sends a token. The rules are in [SECURITY.md](../SECURITY.md).
- The sessions are in a second Redis, because only the middleware writes to the Redis with the news.
- The realm file and the steps for Keycloak are in [keycloak/](keycloak/README.md).

| Address | What it gives |
|---|---|
| `GET /api/v1/articles` | The news, newest first. Filters: `club`, `league`, `newspaper`, `q`, `from`, `to`. Pages: `cursor`, `limit` |
| `GET /api/v1/articles/{id}` | One article, with its text when it is free |
| `GET /api/v1/articles/live` | New and changed articles as they arrive (server-sent events) |
| `GET /api/v1/clubs`, `/leagues`, `/websites` | The lists for the filters, and when each website was last checked |
| `GET /api/v1/me` | The signed-in user |
| `POST /api/v1/sign-out` | Ends the session. Browser only |

Every address needs a sign-in. With `SIGN_IN_REQUIRED=false`, everybody can read the articles and the lists, but the live news and the account still need one. A session ends after 12 hours without use, and always after 7 days.

A list comes from Redis only for all news or for one club, and only when Redis has the whole page. Every other filter goes to PostgreSQL.

| What stops | What the user sees |
|---|---|
| Redis with the news | The same news, from PostgreSQL. No live news |
| PostgreSQL | The recent news of all clubs or of one club, from Redis. Older news, the other filters and the lists of clubs and websites give 503 |
| Article storage | Everything, but the text of an older article gives 503 |
| Keycloak | Users who are signed in continue. Nobody new can sign in |
| Session Redis | 503 for everyone who uses the browser |

## Settings

All settings are environment variables. The first five are required.

| Name | Default | Notes |
|---|---|---|
| `APP_URL` | | The address of the app in the browser, without `/` at the end |
| `KEYCLOAK_ISSUER` | | The public address of the realm, for example `https://login.example.com/realms/sports-news` |
| `KEYCLOAK_CLIENT_SECRET` | | |
| `SESSION_REDIS_HOST` | | Not the Redis with the news |
| `SESSION_REDIS_PASSWORD` | | |
| `SIGN_IN_REQUIRED` | `true` | `false` opens the news to everybody who can reach the backend. Use it only for made-up news |
| `SESSION_REDIS_PORT` | `6379` | |
| `KEYCLOAK_INTERNAL_URL` | the issuer | The address of the same realm for the backend, inside Docker |
| `KEYCLOAK_CLIENT_ID` | `sports-news-pwa` | |
| `DATABASE_URL` | `jdbc:postgresql://localhost:5432/news` | |
| `DATABASE_USER` | `news_reader` | The read-only user |
| `DATABASE_PASSWORD` | empty | |
| `REDIS_HOST`, `REDIS_PORT` | `localhost`, `6379` | The Redis with the news |
| `REDIS_PASSWORD` | empty | |
| `STORAGE_ENDPOINT` | `http://localhost:3900` | |
| `STORAGE_REGION`, `STORAGE_BUCKET` | `garage`, `articles` | |
| `STORAGE_ACCESS_KEY`, `STORAGE_SECRET_KEY` | empty | A key that can only read |

The leagues and the allowed websites are in [application.yaml](src/main/resources/application.yaml).

The web server of the frontend passes `/api`, `/oauth2` and `/login/oauth2` to port 8080, on the same address as the app. It must replace the `X-Forwarded` headers of the browser with its own, and must not buffer `/api/v1/articles/live`. Port 8081 has only the health page, `/actuator/health`. Keep it inside Docker.

## Code

All packages are in `src/main/java/pt/sportsnews/backend/`.

| Package | Job |
|---|---|
| `web` | The addresses, the checks of each request and the live stream |
| `news` | The types, and the interfaces between `web` and `store` |
| `store` | Reads Redis, PostgreSQL and the article storage. `FallbackNewsReader` chooses between them |
| `security` | Sign-in, sessions, CSRF and tokens |

## Docker

```bash
docker build -t backend .
docker run --env-file .env -p 8080:8080 --stop-timeout 35 backend
```

The image does not run as root. The settings are in the file `.env`, which Git ignores.

## Checks

You need Java 21, Maven 3.9 and Docker. The tests start PostgreSQL, Redis, Garage and Keycloak in containers, and use only made-up news.

```bash
mvn spotless:apply
mvn verify
```

`mvn verify` checks the format, compiles with all warnings as errors, and runs all tests.

## Known limits

- The sign-in with the real Google was not tried. In the tests, a second Keycloak realm plays Google.
- A user who is disabled in Keycloak keeps an open session until it ends. To end all sessions at once, empty the session Redis.
- The search reads every title until the page is full, because it has no index. That is fine for a small database.
