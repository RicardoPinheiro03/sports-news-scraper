# PRODUCT.md

## Problem

Portuguese sports news is spread over several newspaper sites. Checking each one takes time, and the same story appears many times.

## Goal

Collect headlines from Portuguese sports newspapers into one local, searchable list. Each item links to the original article. Premium articles are to be ignored; they can be listed, but on the PWA link, it will automatically open a new tab and redirect the user to the original link.

## User

The owner, for personal and learning use. In second plan, to be used to anyone that wants to be informed about the sports subjects across Portugal and wherever it matters.

## Version 1

- Collect article metadata: source, title, URL, publish time, section.
- Save each article once, even after many runs.
- List articles from the command line, filtered by source, date and text.
- Show the result of each run: found, new, failed.
- Continue with the other sources when one source fails.

## Non-goals for version 1

- Article body text, images or paywalled content.
- Public website or API.
- User accounts.
- Real-time updates.
- AI summaries, chat or RAG.
- Grouping of similar stories from different newspapers.

## Success criteria

- Two runs on the same input create zero duplicates.
- A changed page layout gives a clear error, not silent data loss.
- A new source needs one new adapter, its fixtures and one registry entry.
- Seven days of scheduled runs finish without manual repair.

## Open questions for the owner

1. Is this only for personal use, or will it be public? Public use needs a new review of `docs/SOURCES.md`.
2. Football only, or all sports?
3. How fresh must the news be? The plan uses one run per hour. **(assumed)**
4. Is a web page wanted after version 1?
