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

The owner asked for a first version without more questions, so Claude chose this. The owner can change it:

- At the first start, the scraper brings all articles that are on the first page of each club: about 4 for each club on A Bola, and 20 to 27 on Record.
- After a restart it does the same again. The middleware removes the repeated articles.

Already in `ARCHITECTURE.md`: a premium article has a title and a link, but no text.

## Done when

- Each of the 18 clubs has news from both websites after the first check.
- An article without a clear sign that it is free has no text.

## Open questions

1. Does the owner agree with the choice for the first start?
