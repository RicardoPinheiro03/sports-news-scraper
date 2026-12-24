# ROADMAP.md

States: `[ ]` open, `[x]` done. Task rules are in `AGENTS.md`. The design is in `ARCHITECTURE.md`.

## Milestone 1: collect the news of the Primeira Liga clubs

### [x] T01 Scraper project setup
Depends on: none

- `uv` project in `scraper/` with a `src` layout, Ruff, mypy and pytest.
- `sports-news --help` works.
- GitHub Actions runs all checks on each pull request, with read-only permissions.
- `README.md` explains setup and use.

### [x] T02 Article message and link cleanup
Depends on: T01

- The article message has the fields that the data model needs, and its format is in `contracts/`.
- Tests cover tracking parameters, fragments, host case and Lisbon time in summer and winter.

### [x] T03 Fetcher
Depends on: T01

- Follows the website rules in "Failure rules" and the request rules in `docs/SOURCES.md`.
- Refuses a source that is not `approved`.
- Tests use a fake transport and a fake clock. No real waiting.

### [x] T04 Website readers and the club map
Depends on: T02

- Each website has its XPath rules, and the club map has the pages of the 18 Primeira Liga clubs.
- Each reader has the three parser tests from `AGENTS.md`.
- Premium articles have a title and no text.

### [x] T05 Check loop and RabbitMQ
Depends on: T03, T04

- One always-on container per website, with the two heartbeat settings.
- A link is marked as seen only after RabbitMQ confirms the message.
- One failed website does not stop the others.

### [x] T06 Source approval (owner only)
Depends on: none

- At least one source is `approved` in `docs/SOURCES.md`.

### [ ] T07 First live check
Depends on: T05, T06

- One live check sends the news of an approved source to RabbitMQ.
- A second check on unchanged content sends nothing.

## Milestone 2: save and clean the news

Middleware, PostgreSQL, article storage, normalizer and Redis. The other tasks are written after milestone 1.

### [x] T20 Middleware, first version
Depends on: the message format of T02

- Reads the articles and the check reports from RabbitMQ. An unreadable message goes to the queue `failed`.
- Saves each article once, also when it arrives twice, on two club pages or from SAPO.
- Calls the normalizer, tries again after an error, and fills Redis.
- Each row of "Our own parts" in the failure rules that touches the middleware has a test.

## Milestone 3: read the news

PWA backend, PWA frontend and Keycloak. The other tasks are written after milestone 2.

### [x] T30 PWA backend, first version
Depends on: the storage format of the middleware

- `contracts/api/openapi.yaml` describes the API, and a test compares every answer with it.
- Lists the news with filters and pages, gives the text of a free article, and sends new articles live.
- Reads Redis first, then PostgreSQL and the article storage. Each one can stop without stopping the app.
- Sign-in with Keycloak, always with 2FA. Every address needs a sign-in. A test uses a real Keycloak.

## Milestone 4: runs alone

- Seven days run without manual repair.
- Each failure in the "Failure rules" table has a test.
- The system moves to a Kubernetes cluster.
- Owner decision: where the cluster runs, and a monthly budget.

## Later

- Clubs and leagues outside the Primeira Liga.
- A check interval under 5 minutes.
- Retention policy: how long to keep raw and old article text.
- Observability: alerts, a status page, dashboards.
- Android app.
- Grouping of similar stories.
- Search inside the article text.
