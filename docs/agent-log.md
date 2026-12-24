# Agent log

The build orchestrator adds one line for each finished task. The person or session that runs the review fills in the last two columns.
After about 10 tasks, use this table to check the score limits in `AGENTS.md`.

| Date | Task | Component | Score | Model | Builders | Review rounds | Result |
|---|---|---|---|---|---|---|---|
| 2026-12-24 | Normalizer, first version (no roadmap task yet) | normalizer | 7 | Opus | 3 | 3 | pass on ac6fd9d |
| 2026-12-24 | First news feed | frontend | 5 | Opus plan, Sonnet and Opus | 2 | 3 | Verify pass, code-review pass at 313c0fe |
| 2026-12-24 | T20 Middleware, first version | middleware | 9 | Opus | 8, at most 3 at once | 3 | pass, waits for the owner |
| 2026-12-24 | T01 to T05: first scraper version | scraper | 7 | Opus, with Sonnet for 3 pieces | 5 | 4 | Pass for verify and code-review on 3679451. Two small problems are left for a next change |
| 2026-12-24 | T30 PWA backend, first version | backend | 7 | Opus | 3 | 3 | pass (c18a98d) |
