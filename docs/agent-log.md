# Agent log

The build orchestrator adds one line for each finished task. The person or session that runs the review fills in the last two columns.
After about 10 tasks, use this table to check the score limits in `AGENTS.md`.

| Date | Task | Component | Score | Model | Builders | Review rounds | Result |
|---|---|---|---|---|---|---|---|
| 2026-12-24 | Normalizer, first version (no roadmap task yet) | normalizer | 7 | Opus | 3 | 3 | pass on ac6fd9d |
| 2026-12-24 | First news feed | frontend | 5 | Opus plan, Sonnet and Opus | 2 | 3 | Verify pass, code-review pass at 313c0fe |
| 2026-12-24 | T20 Middleware, first version | middleware | 9 | Opus | 8, at most 3 at once | 3 | pass, waits for the owner |
| 2026-12-24 | T01 to T05: first scraper version | scraper | 7 | Opus, with Sonnet for 3 pieces | 5 | 4 | Pass for verify and code-review on 3679451. Two small problems are left for a next change |
| 2026-12-25 | Hide "Entrar" while everybody can read the news (no roadmap task yet) | frontend | 3 | Opus | 1, the main session | 1 | pass on f11f403 |
| 2026-12-25 | Setting that opens the news without a sign-in (no roadmap task yet) | backend | 5 | Opus | 1, the main session | 1 | pass on bcc09bd |
| 2026-12-25 | Public mode with HTTPS (no roadmap task yet) | deploy | 6 | Opus | 1, the main session | 2 | pass on b32c62a |
| 2026-12-25 | File that opens the made-up news to everybody (no roadmap task yet) | deploy | 3 | Opus | 1, the main session | 2 | pass on 610f7f8 |
| 2026-12-24 | T30 PWA backend, first version | backend | 7 | Opus | 3 | 3 | pass (c18a98d) |
| 2026-12-24 | All parts together with Docker Compose, and end-to-end tests (no roadmap task yet) | deploy | 6 | Opus | 1, the main session | 2 | verify pass on 65494a9. Code-review: all findings fixed after round 2, the last one-line fix checked by the main session only |
| 2026-12-25 | Run of all parts with real news (no roadmap task yet) | deploy | 5 | Opus | 1, the main session | 2 | Pass for verify and code-review on 462e0f7, in the fourth look |
| 2026-12-25 | Remove article cards and Instagram links from the text (no roadmap task yet) | normalizer | 2 | Opus | 1, the main session | 2 | Pass for verify and code-review on 8f4d187 |
