# S2: Club map and tags

State: `discussing`

## Goal

The scraper visits only the pages of the clubs that the owner follows, and each article gets the right club as its tag.

## Owner's view

- The scraper follows only happy paths: pages where there is always news to read.
- A mapper keeps the list of all clubs and their addresses before the scraper runs.
- The scraper is limited to some clubs and leagues, so it does not tire the websites.

## Claude's view

- Start with one file that is edited by hand. With a few clubs, it is quick to write and easy to check.
- Add a mapper program when the list is long. It is one more part to build, and it breaks when a website changes its menus.
- The scraper reads the map in the same way in both cases, so the change is small.

## Decision

Not decided yet.

Already in `ARCHITECTURE.md`: a tag is a club, it comes from the club's page, and an article on two club pages has two tags.

## Done when

Written after the decision.

## Open questions

1. Is the map a file edited by hand, a mapper program, or a file now and a mapper later?
2. Which clubs and leagues come after Benfica?
