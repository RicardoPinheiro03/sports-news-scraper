# PRODUCT.md

## Problem

Portuguese sports news is spread over several newspaper sites. Checking each one takes time, and the same story appears many times.

## Goal

Collect headlines from Portuguese sports newspapers into one local, searchable list. Each item links to the original article. 

Free articles are readable on the application, with a link to the original.

Premium articles are not readable on the application. Titles will be fetched, but no content will be shown. They open on the newspaper's site.

## User

The owner, for personal and learning use. 

In second plan, to be used to anyone that wants to be informed about the sports subjects across Portugal and wherever it matters.

## Version 1

- Collect article metadata: source, title, URL, publish time, section. Also collect the full text of free articles.
- Save each article once, even after many runs.
- List articles from the command line, filtered by source, date and text.
- Show the result of each run: found, new, failed.
- Continue with the other sources when one source fails.
- Titles and articles normalized, this is, characters like tildes and accents should appear regular.

## Non-goals for version 1

- Images (images that are not public will be replaced with public ones).
- Public website.
- Real-time updates.
- AI summaries, chat or RAG.
- Grouping of similar stories from different newspapers. Also applicable to stories about one particular club/league.

## Success criteria

- Two runs on the same input create zero duplicates.
- A changed page layout gives a clear error, not silent data loss.
- A new source needs one new adapter, its fixtures and one registry entry.
- Seven days of scheduled runs finish without manual repair.

## Open questions for the owner

3. How fresh must the news be? The plan uses one run per hour.
    Should run every time that there is a new article posted. The scraper will be limited to some clubs/leagues. However, the scraper shouldn't fatigue the websites with requests.
4. Is a web page wanted after version 1?
    The idea is to have a PWA that will progress to an Android app.

## Decided

- 2026-12-24: the app needs sign-in, with Google or with a username and password, and always with a 2FA code.
- 2026-12-24: private use now, maybe public later. Public use needs a new review of `docs/SOURCES.md` first.
