---
name: verify
description: Run the changed component and prove that the feature works, with fake data. Use it before code-review.
---

Tests and type checks are not enough here: run the app and look at what it does.

1. Read the acceptance criteria. Write down what you must see when the feature works.
2. Find how to start the component in its `README.md`, for example `scraper/README.md`.
3. Run the feature with fake data:
   - **Never send a request to a live website.** The commands `sports-news check` and `sports-news run` do that, so do not use them with the real network.
   - For the scraper, write a small script in a temporary folder outside the repo. It builds the real scraper objects with a fake HTTP transport that returns the pages in `scraper/tests/fixtures/`, and a fake clock. Then it runs one check and prints the output.
   - For the frontend, open the app in a real browser with a small Playwright script in a temporary folder outside the repo. Use `npm run dev` for the made-up news. For the normal version, use `npm run build` and `npm run preview`, and let the script answer `/api/` in place of the backend. Take screenshots at 320px and on a wide screen, in light and dark mode, and look at them. Do not open the links to the newspapers.
4. Try the normal case, then one case that must fail, such as a changed page layout or an API error.
5. Compare the output with step 1.

Report the commands, the important output, and "pass" or "fail". If you could not run the feature, report "not verified" and why. Never call that a pass.
