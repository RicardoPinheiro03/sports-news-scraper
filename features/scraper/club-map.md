# S2: Club map and tags

State: `decided`

## Goal

The scraper visits only the pages of the clubs that the owner follows, and each article gets the right club as its tag.

## Owner's view

- The scraper follows only happy paths: pages where there is always news to read.
- A mapper keeps the list of all clubs and their addresses before the scraper runs.
- The scraper is limited to some clubs and leagues, so it does not tire the websites.
- We update the club map along the way.

## Claude's view

- Start with one file that is edited by hand. With a few clubs, it is quick to write and easy to check.
- Add a mapper program when the list is long. It is one more part to build, and it breaks when a website changes its menus.
- The scraper reads the map in the same way in both cases, so the change is small.

## Decision

- The club map is one file, edited by hand. It starts with Benfica.
- We add clubs and leagues along the way, when the owner wants them. There is no fixed list now.
- There is no mapper program for now. It stays a possible later step, for when the list is long.

Already in `ARCHITECTURE.md`: a tag is a club, it comes from the club's page, and an article on two club pages has two tags.

## Done when

- The scraper visits only the club pages that are in the file.
- Adding a club changes only this file, not the scraper code.
- Each article gets the tag of the club page where it was found, and an article on two club pages gets two tags.
- A club page with no news gives an error that names the club and the website.

## Open questions

None.
