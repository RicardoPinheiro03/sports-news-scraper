# S9: Fast and light container

State: `discussing`

## Goal

The scraper container starts quickly, uses little memory and CPU, and spends no more time on a check than the request pause needs.

## Owner's view

- Enhance the performance of the Docker container.
- Use Python.

## Claude's view

Most of the time in a check is waiting, not computing. 18 club pages with 5 seconds between requests take about 90 seconds in any language. So Python is fast enough, and these steps help most:

- **Fewer requests:** ask only for pages that changed (`ETag`, `Last-Modified`), and read each article once.
- **Faster requests:** keep one connection open per website, and ask for compressed pages.
- **Work during the pause:** read a page and send its articles to RabbitMQ while the scraper waits for the next request.
- **Fast page reading:** use an XPath library that is written in C, such as `lxml`, and prepare the XPath rules once at the start.
- **Small image:** build in two steps, so the final image has only Python, the libraries and our code. Use a `slim` Python image, because many Python libraries are harder to install on Alpine.
- **Quick start:** compile the Python files when the image is built, not when the container starts.
- **Limits:** give each container a memory and a CPU limit, so one website can't slow down the others.

The two websites already run at the same time, because each one has its own container.

The 5-second pause stays. A shorter one is faster, but it can get the scraper blocked.

## Decision

Python is decided. For the first version, Claude used all the steps above. The owner can change them.

## Done when

Proposed by Claude, and measured with fake pages in the first build:

| Goal | Result |
|---|---|
| The image is smaller than 200 MB | 151 MB |
| The container starts in less than 3 seconds | 1.3 seconds |
| Less than 150 MB of memory during a check of 18 clubs | 48 MB |
| One connection for all requests of a check | Yes |

## Open questions

1. Does the owner agree with the steps and the limits above, after seeing the first version?
