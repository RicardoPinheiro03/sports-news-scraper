# Sources

Checked on 2026-12-24 from summaries of `robots.txt`, the A Bola terms and the Record subscriber terms. The O Jogo terms could not be opened. The owner must read the full terms before approval. This is not legal advice.

Only the owner can approve a source. **The owner approved A Bola and Record on 2026-12-24**, for private use, after seeing the points about their terms in this table.

| Source | State | robots.txt | Terms |
|---|---|---|---|
| A Bola | `approved` | General agents allowed, with blocked paths | Unclear: one part allows copies for information with the source named, another needs permission |
| Record | `approved` | General agents allowed, with blocked paths | Forbid reproduction without written permission |
| O Jogo | `blocked` | Header forbids crawlers and offers a user license | Permission needed |
| SAPO | `pending` | Not checked. It refused an automatic page reader on 2026-12-24 | Not checked |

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

## SAPO

- Site: `https://sapo.pt/desporto`
- Backup source with news from A Bola, Record and O Jogo.
- Check `robots.txt` first. If it does not allow our scraper, SAPO can't be used.

## Use

- Now: private, non-commercial use by the owner. Store metadata, links and the text of free articles.
- The check above covered only headlines and links. Full text was chosen on 2026-12-24 and still needs its own check. This is paused for now.
- Later, maybe public: no launch before a new legal review of every source.
- Portuguese law does not define "very short extracts". Do not assume that public headlines are allowed.

## How the owner approves a source

1. Read the current terms and `robots.txt`.
2. Confirm that the planned use is allowed, or get written permission.
3. Set the state to `approved` and add the date and reason here.

## Request rules

- Read `robots.txt` at the start of each run and obey it.
- One request at a time per site, with at least 5 seconds between requests.
- At most one light check every 5 minutes per site. A light check reads only the list of latest news. Visit other pages only when that list shows something new.
- Prefer, in order: official API, RSS, news sitemap, section page. For one club we use its section page, because it is one request and it already contains only the news of that club.
- Use an honest User-Agent with the project name and a contact URL.
- Use `ETag` and `Last-Modified` when the site supports them.
