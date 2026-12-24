# ROADMAP.md

States: `[ ]` open, `[x]` done. Task rules are in `AGENTS.md`.

## Milestone 1: works offline

### [ ] T01 Project setup
Depends on: none

- `uv` project with a `src` layout, Ruff, mypy and pytest.
- `sports-news --help` works.
- GitHub Actions runs all checks on each pull request, with read-only permissions.
- `README.md` explains setup and use.

### [ ] T02 Models and URL cleanup
Depends on: T01

- `Article` and `RunResult` match `ARCHITECTURE.md`.
- Tests cover tracking parameters, fragments, host case and Lisbon time in summer and winter.

### [ ] T03 SQLite storage
Depends on: T02

- Saving the same article twice keeps one row.
- A changed title is updated and `first_seen_at` stays the same.
- Queries filter by source, date and text.

### [ ] T04 Fetcher
Depends on: T01

- Implements the failure rules and request rules.
- Refuses a source that is not `approved`.
- Tests use a fake transport and a fake clock. No real waiting.

### [ ] T05 Pipeline and CLI
Depends on: T02, T03, T04

- `collect` and `list` work with a fake source.
- One failed source does not stop the others.
- Exit codes match `ARCHITECTURE.md`.

## Milestone 2: first real source

### [ ] T06 Source approval (owner only)
Depends on: none

- At least one source is `approved` in `docs/SOURCES.md`.

### [ ] T07 First adapter
Depends on: T05, T06

- Uses the best allowed discovery method.
- Has the three parser tests from `AGENTS.md`.
- One manual live run saves articles. A second run on unchanged content adds none.

## Milestone 3: runs alone

### [ ] T08 Container
Depends on: T05

- Small image, non-root user, database path from an environment variable.
- Works with Podman and Docker.

### [ ] T09 Local schedule
Depends on: T07, T08

- A systemd user timer runs `collect` once per hour.
- Logs show the result of each run.
- Seven days run without manual repair.

### [ ] T10 Cloud decision (owner only)
Depends on: T09

- Decide if a cloud is needed, and set a monthly budget.
- Choose storage first. SQLite on a container's local disk is lost after the run.

## Later

- Second source.
- PWA with a private, read-only way to get the data. Then an Android app.
- Grouping of similar stories.
- Search with embeddings.
