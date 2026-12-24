# Middleware features

| ID | Feature | State |
|---|---|---|
| M1 | Receive the news from RabbitMQ, and put unreadable messages aside | `idea` |
| M2 | Remove duplicates: same link, or same news from SAPO | `idea` |
| M3 | Save the article in PostgreSQL and its text in the article storage | `idea` |
| M4 | Send the news to the normalizer, and try again when it fails | `idea` |
| M5 | Replace an article when the newspaper changes it | `idea` |
| M6 | Keep the newest news in Redis | `idea` |
| M7 | Announce each new article, so that the PWA can show it live | `idea` |
