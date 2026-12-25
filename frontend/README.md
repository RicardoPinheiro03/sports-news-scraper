# Frontend

The news feed of the app, built with React and TypeScript. It has a menu with the three big clubs and the competitions that the backend knows, a login button, and sign-out. The backend says where each article opens: in the app, at `/artigo/<id>`, or on the newspaper's website, for example for a premium article. It works on phones and computers, in light and dark mode. The interface is in Portuguese.

`npm run dev` shows made-up news, so you can work without the [backend](../backend/README.md). There, the login button only shows a message.

## Start

You need Node.js 22.12 or newer. Run everything in this folder.

```bash
npm ci
npm run dev
```

The development server does not pass requests on to a backend. To see real news, run `npm run build` and serve the folder `dist` as described in "The web server".

## Browsers

The app needs Safari 17.5 or newer, also on an iPhone, because of the colours for light and dark mode (`light-dark()`) and `AbortSignal.any`.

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

| Command                             | News                                     | Login button                                                  |
| ----------------------------------- | ---------------------------------------- | ------------------------------------------------------------- |
| `npm run dev`, `npm run build:demo` | Made up, from `src/api/demo.ts`          | Shows a message                                               |
| `npm run build`                     | From the backend, `GET /api/v1/articles` | Opens the Keycloak sign-in. Then it shows the name and "Sair" |

## The API

The API is described in [openapi.yaml](../contracts/api/openapi.yaml). The app checks each answer: a field that the app uses must be there and be right, and an unknown field is ignored.

| Address                     | The app uses it for                                      |
| --------------------------- | -------------------------------------------------------- |
| `GET /api/v1/articles`      | The feed, with the options `club`, `league` and `cursor` |
| `GET /api/v1/articles/{id}` | The page of one article                                  |
| `GET /api/v1/leagues`       | The competitions in the menu                             |
| `GET /api/v1/clubs`         | The names of the clubs on an article                     |
| `GET /api/v1/me`            | The name of the user, and the cookie `XSRF-TOKEN`        |
| `POST /api/v1/sign-out`     | Signing out                                              |

- The menu always has the same three clubs, from `src/filters.ts`. Their ids must be the same as in the API.
- When the leagues or clubs do not load, the feed still works. The menu then has only the clubs, and an article can show the id of a club. A reload tries again.
- An address with a league, such as `/?liga=primeira-liga`, waits for the list of leagues. An unknown league shows all news.
- Sign-out sends the value of the cookie `XSRF-TOKEN` in the header `X-XSRF-TOKEN`, so JavaScript must be able to read that cookie. Then the app opens `redirectTo` from the answer.
- After a sign-in that did not work, the backend opens `/?signin=failed`.
- After a 401 of the news, the header shows "Entrar". When nobody is signed in and the news still comes, everybody can read it (`SIGN_IN_REQUIRED=false` in the backend), so the button is hidden. It comes back by itself when the news needs a sign-in again.
- When `/api/v1/me` fails in another way, it shows "Tentar de novo", because the user may still be signed in.
- After a sign-out, the news of the user leave the page at once.
- Open point: when the session has already ended, "Sair" gets a 401 without `redirectTo`. The user is then signed out of the app, but not of Keycloak, so the next "Entrar" may not ask for a password.

The app does not use these parts of the API yet: live news (`/api/v1/articles/live`), the time of the last check (`/api/v1/websites`), and the search, dates and newspaper filter of the feed.

## Code

All files are in `src/`.

| File                                       | Job                                                         |
| ------------------------------------------ | ----------------------------------------------------------- |
| `main.tsx`, `App.tsx`                      | Start the app, and choose the page from the address         |
| `api/http.ts`, `api/session.ts`            | Call the backend                                            |
| `api/parse.ts`                             | Checks the answers                                          |
| `api/demo.ts`                              | The made-up news                                            |
| `components/`                              | The feed, one article, the menu and the account             |
| `filters.ts`, `lists.ts`                   | The three clubs, the address of a filter, leagues and clubs |
| `feedMemory.ts`                            | Keeps the feed and the place for the way back               |
| `links.ts`                                 | Which links may open                                        |
| `styles.css`, `account.css`, `article.css` | The look, in light and dark mode                            |

There is no router and no state library. The only runtime dependencies are `react` and `react-dom`.

## The web server

- The app and the backend have the same address. The web server must pass `/api`, `/oauth2` and `/login/oauth2` to the backend.
- It must give `index.html` for `/artigo/<id>`, so that a reload works.

## Security

- Titles are always shown as text. ESLint refuses code that inserts HTML.
- A link opens only with `https` and only on a newspaper's own domain (`src/links.ts`).
- The app never saves the name or a token in the browser.
- The build adds a Content Security Policy to the page. The server that hosts the app must also send `frame-ancestors 'none'` as a header.
