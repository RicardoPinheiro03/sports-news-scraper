# Agent log

The build orchestrator adds one line for each finished task. The person or session that runs the review fills in the last two columns.
After about 10 tasks, use this table to check the score limits in `AGENTS.md`.

| Date | Task | Component | Score | Model | Builders | Review rounds | Result |
|---|---|---|---|---|---|---|---|
| 2026-12-24 | T01 to T05: first scraper version | scraper | 7 | Opus, with Sonnet for 3 pieces | 5 | 3 | Verify passed. Code-review found 1 last problem in round 3. It is fixed with tests, but not reviewed again |
