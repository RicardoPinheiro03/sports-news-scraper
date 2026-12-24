# S2: Club map and tags

State: `decided`

## Goal

The scraper visits only the pages of the clubs that the owner follows, and each article gets the right club as its tag.

## Owner's view

- The scraper follows only happy paths: pages where there is always news to read.
- A mapper keeps the list of all clubs and their addresses before the scraper runs.
- The scraper is limited to some clubs and leagues, so it does not tire the websites.
- We update the club map along the way.
- The file is mounted into the container.
- The first version has only the clubs of the Primeira Liga. We make it larger later.
- Scrape all the clubs as soon as there is relevant news.

## Claude's view

- Start with one file that is edited by hand. With a few clubs, it is quick to write and easy to check.
- Add a mapper program when the list is long. It is one more part to build, and it breaks when a website changes its menus.
- The scraper reads the map in the same way in both cases, so the change is small.
- Mount the file read-only, because the scraper never needs to change it.
- Clubs go up and down each summer, so someone must update the file once per season.
- With 18 clubs, visiting every club page after each new article is 18 requests per website. At 5 seconds each, that takes 90 seconds. The scraper could visit the clubs in groups instead.

## Decision

- The club map is one file, edited by hand and mounted into the container. A change to the list needs no new container image.
- The first version has the 18 clubs of the Primeira Liga, listed below.
- When the website's list of latest news shows a new article, the scraper visits all the club pages in the same check. When there is nothing new, it visits none.
- We add other clubs and leagues along the way, when the owner wants them.
- There is no mapper program for now. It stays a possible later step, for when the list is long.

Already in `ARCHITECTURE.md`: a tag is a club, it comes from the club's page, and an article on two club pages has two tags.

### Clubs in the first version

Primeira Liga, season 2026/27, checked on 2026-12-24:

Académico de Viseu, Alverca, Arouca, Benfica, Braga, Casa Pia, Estoril Praia, Estrela da Amadora, Famalicão, Gil Vicente, Marítimo, Moreirense, Nacional, Porto, Rio Ave, Santa Clara, Sporting, Vitória de Guimarães.

The address of each club page is added when we build the feature.

## Done when

- The scraper visits only the club pages that are in the file.
- Adding a club changes only the mounted file, not the scraper code or its container image.
- Each article gets the tag of the club page where it was found, and an article on two club pages gets two tags.
- A check with a new article visits every club page once, and a check without one visits none.
- A club page with no news gives an error that names the club and the website.

## Open questions

None.
