# S1: Benfica news of A Bola and Record

State: `discussing`

## Goal

The scraper brings the Benfica news of A Bola and Record: the title, and the full text when the article is free.

## Owner's view

- Start with Benfica news from the newspapers' websites.
- Show the title and the full article as they are on the newspaper's website.

## Claude's view

- At the first start, take only the articles that are on the first page of each club page. It gives the app some news at once, with few requests.
- Do not go back to older pages. That means many requests, and old news has little value.

## Decision

Not decided yet.

Already in `ARCHITECTURE.md`: a premium article has a title and a link, but no text.

## Done when

Written after the decision.

## Open questions

1. Which articles does the scraper bring at its first start?
