# Sources

Checked on 2026-12-24 from `robots.txt` and search extracts of the site terms. The full terms were not reviewed. This is not legal advice.

**No source is approved yet.** Only the owner can approve one.

| Source | State | robots.txt | Terms |
|---|---|---|---|
| A Bola | `pending` | General agents allowed, with blocked paths | Restrict reuse of content |
| Record | `pending` | General agents allowed, with blocked paths | Forbid reproduction without written permission |
| O Jogo | `blocked` | Header forbids crawlers and offers a user license | Permission needed |

## A Bola

- Site: `https://www.abola.pt`
- Terms: `https://abola.pt/termos-e-condicoes`
- Blocked paths include `/admin`, `/api`, `/cdn-cgi`, `/livewire`, `/oauth`, `/profile`, `/_/`.
- Blocked query parameters: `q=`, `sort=`, `jw_start=`.
- `robots.txt` lists news and article sitemaps. Prefer these over HTML pages.

## Record

- Site: `https://www.record.pt`
- Blocked paths: `/4196/`, `/pesquisa`.
- Several AI crawlers are blocked by name, such as GPTBot and CCBot.
- `/sitemaps/sitemap.xml` lists section pages and has no article titles or publish times.
- `/sitemap` is also listed. Its content was not checked.

## O Jogo

- Site: `https://www.ojogo.pt`
- Do not build an adapter before the publisher gives permission.

## How the owner approves a source

1. Read the current terms and `robots.txt`.
2. Confirm that the planned use is allowed, or get written permission.
3. Set the state to `approved` and add the date and reason here.

## Request rules

- Read `robots.txt` at the start of each run and obey it.
- One request at a time per site, with at least 5 seconds between requests.
- At most one run per hour.
- Prefer, in order: official API, RSS, news sitemap, section page.
- Use an honest User-Agent with the project name and a contact URL.
- Use `ETag` and `Last-Modified` when the site supports them.
