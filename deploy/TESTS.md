# End-to-end tests

These tests start all parts together, in their own containers and with their own data, so they never touch an app that already runs. They use the made-up website, a real Keycloak and a real browser. No test sends a request to a newspaper.

Run them with `uv run pytest e2e`, see [README.md](README.md#tests). GitHub runs them on each pull request that changes an app. After a run, `e2e-logs.txt` has the logs of all parts.

## The way of the news ([test_1_news.py](e2e/test_1_news.py))

1. News from the website of A Bola and of Record reaches the app, with the right title, time, address and clubs. An article on the pages of two clubs is one article with both clubs.
2. The text is clean and complete: paragraphs, subheadings, quotes and lists stay. The ad, the "read also" link and the hidden script are gone.
3. A premium article has a title and no text.
4. The app knows when each website was last checked.
5. The filters for club, league, newspaper and words show only the right news.
6. The same article three times is still one article.
7. A changed article replaces the old one.
8. A message that nobody can read goes to the queue `failed`, and the next news still arrives.
9. A new article reaches an open browser as a live message.

## The user ([test_2_user.py](e2e/test_2_user.py))

10. The first sign-in asks for the authenticator app, a new password and the recovery codes. All other tests use this account.
11. The user chooses a club, opens an article, reads it and loads the page again, on a phone and on a computer. The browser reports no error.
12. A premium article opens on the newspaper's website.
13. A visitor without an account sees no news, and gets nothing from the API.
14. A wrong password and a wrong code are refused.
15. After a sign-out, the next sign-in asks for the password again. Another browser stays signed in.

## What must not be possible ([test_3_walls.py](e2e/test_3_walls.py))

16. Only the app and the sign-in have an open port, and only for this computer.
17. The scrapers with made-up news can't reach the internet.
18. The backend can only read the database and the storage.
19. The news and the accounts are apart: no database user can open the other database.

## One part stops ([test_4_outages.py](e2e/test_4_outages.py))

20. The middleware, the normalizer, the storage, PostgreSQL or Redis stops while news arrives. The user can still read. After the restart, the news arrives once, with its text.
21. RabbitMQ restarts while news is waiting. Nothing is lost.
22. Keycloak stops. Users who are signed in continue, and after the restart a new sign-in works.
23. Everything stops and starts again. The news, the account and the sign-in are still there.

## Open for the internet ([test_5_public.py](e2e/test_5_public.py))

A second copy of the app runs in the public mode, with names that do not exist and certificates that it makes itself.

24. A new user signs in for the first time over HTTPS, reads the news and signs out.
25. HTTP leads to HTTPS, for both names.
26. The sign-in name shows only the sign-in. The admin pages and the realm `master` stay closed, also with tricks in the address or a change of protocol.
27. False headers of a stranger do not change where the sign-in leads.
28. The owner reaches the admin pages on the server itself.
29. The certificates stay after a restart of the web server.
30. With the file `compose.open.yaml`, a visitor reads the news without a sign-in. The account stays closed. Without the file, the news is closed again.

## Not tested here

- Real certificates from Let's Encrypt, because they need a real name and an open port.
- Google sign-in.
- Real news websites. The workflow "Live run" does that, see [README.md](README.md#a-run-with-real-news).
- A scraper that can't reach RabbitMQ. It sends again at its next check, 5 minutes later, and its own tests cover this.
- Many users at the same time.
- The loss of a disk. There are no backups yet.
