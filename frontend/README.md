# Frontend

The news feed of the app, built with React and TypeScript. It has a menu with the three big clubs and the main competitions, and a login button. A free article is read in the app, at `/artigo/<id>`. A premium article, or one that may be premium, opens on the newspaper's website. It works on phones and computers, in light and dark mode. The interface is in Portuguese.

There is no backend yet. So `npm run dev` shows made-up news, and the login button only says that sign-in is not ready.

## Start

You need Node.js 22.12 or newer. Run everything in this folder.

```bash
npm ci
npm run dev
```

## Checks

```bash
npm run format:check
npm run lint
npm run typecheck
npm test
npm run build
npm run e2e -- --trace off
```

`npm run e2e` opens the app in a real browser. The first time, run `npx playwright install chromium`. No test uses the network: the API is faked.

## Two versions of the app

| Command                             | News                                     | Login button               |
| ----------------------------------- | ---------------------------------------- | -------------------------- |
| `npm run dev`, `npm run build:demo` | Made up, from `src/api/demo.ts`          | Shows a message            |
| `npm run build`                     | From the backend, `GET /api/v1/articles` | Opens the Keycloak sign-in |

## What the app expects from the backend

This is a proposal, until the API is described in `contracts/`.

- `GET /api/v1/articles` gives the newest articles first. The options are `club`, `league` and `cursor`.
- The ids of the clubs and leagues are in `src/filters.ts`.
- The answer is `{ "articles": [...], "nextCursor": "..." }`. `nextCursor` is `null` on the last page.
- An article has `id`, `newspaper`, `title`, `url`, `isPremium`, `publishedAt`, `firstSeenAt` and `clubs`. Times are in UTC, with `Z` or a numeric offset such as `+00:00`. A time without one is refused.
- `GET /api/v1/articles/{id}` gives one article with the same fields and `content`. The answer is 404 when there is no such article.
- `content` is a list of parts: `{ "type": "paragraph" | "subheading" | "quote", "text": "..." }` or `{ "type": "list", "items": ["..."] }`. It is never HTML. `content` is `null` for a premium article. A free article without text is an error.
- The server that hosts the app must give `index.html` for `/artigo/<id>`, so that a reload works.
- The answer is 401 when the user is not signed in. The login button opens `/oauth2/authorization/keycloak`.
- The data model in `ARCHITECTURE.md` has clubs, but no leagues yet. The league filter needs them.

## Security

- Titles are always shown as text. ESLint refuses code that inserts HTML.
- A link opens only with `https` and only on a newspaper's own domain (`src/links.ts`).
- The build adds a Content Security Policy to the page. The server that hosts the app must also send `frame-ancestors 'none'` as a header.
