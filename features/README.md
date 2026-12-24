# Features

What each part of the system does for the user, and why. The design is in `ARCHITECTURE.md`, and the build tasks are in `ROADMAP.md`.

| Folder | Part |
|---|---|
| [scraper](scraper/FEATURES.md) | Scraper |
| [middleware](middleware/FEATURES.md) | Middleware |
| [normalizer](normalizer/FEATURES.md) | Normalizer, which works for the middleware |
| [backend](backend/FEATURES.md) | PWA backend |
| [frontend](frontend/FEATURES.md) | PWA frontend |

We discuss them in this order: scraper, middleware with the normalizer, then the PWA.

## How it works

- Each folder has a `FEATURES.md` with one line per feature.
- A feature gets its own file when we discuss it in detail.
- A feature file keeps the owner's view and Claude's view apart. The "Decision" part is empty until the owner decides.

## States

- `idea`: on the list, not discussed yet.
- `discussing`: it has a file with open questions.
- `decided`: the owner has decided, and it can become a task in `ROADMAP.md`.
- `built`: it is on `main`.

## Parts of a feature file

1. **Goal:** what the user gets.
2. **Owner's view:** what the owner said.
3. **Claude's view:** what Claude suggests, and why.
4. **Decision:** what we build.
5. **Done when:** how we check it.
6. **Open questions**
