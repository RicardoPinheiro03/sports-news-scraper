# S1: Club news of A Bola and Record

State: `discussing`

## Goal

The scraper brings the news of the Primeira Liga clubs from A Bola and Record: the title, and the full text when the article is free.

## Owner's view

- Show the title and the full article as they are on the newspaper's website.
- The first version has only the clubs of the Primeira Liga. We add more later.

## Claude's view

- At the first start, take only the articles on the first page of each club. It gives the app some news at once, with few requests.
- Do not go back to older pages. That means many requests, and old news has little value.

## Decision

Not decided yet.

Already in `ARCHITECTURE.md`: a premium article has a title and a link, but no text.

## Done when

Written after the decision.

## Open questions

1. Which articles does the scraper bring at its first start?
