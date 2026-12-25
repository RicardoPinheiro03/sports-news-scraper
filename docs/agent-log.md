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
| 2026-12-24 | All parts together with Docker Compose, and end-to-end tests (no roadmap task yet) | deploy | 6 | Opus | 1, the main session | 2 | verify pass on 65494a9. Code-review: all findings fixed after round 2, the last one-line fix checked by the main session only |
| 2026-12-25 | Run of all parts with real news (no roadmap task yet) | deploy | 5 | Opus | 1, the main session | 2 | Pass for verify and code-review on a41b6cf. Its three minor findings were fixed after that |
