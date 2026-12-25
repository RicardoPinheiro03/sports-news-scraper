# Run everything together

Starts all parts of the app on one computer with Docker Compose, to try them out. This is not a setup for the public internet: only this computer can open the app. Run all commands in this folder.

```text
 websites ---> scrapers ---> RabbitMQ ---> middleware <---> normalizer
 (made-up or real)                             |
                                               v
                             PostgreSQL, Garage (storage), Redis
                                               |
                                               v
 browser ---> web (Caddy) ---> backend ---> session Redis
    |                             |
    +---------> Keycloak <--------+
```

## Start

You need Git, Docker 25 or newer with Compose 2.24 or newer, and Chrome or Firefox. Safari does not keep the sign-in without HTTPS.

```bash
./new-env.sh                          # makes .env with new passwords, only the first time
docker compose up -d --build --wait   # the first build takes several minutes
./add-user.sh ana                     # makes an account, and shows its first password
```

Then open <http://localhost:8080> and press "Entrar". The first sign-in asks for an authenticator app on your phone, a new password, and to save the recovery codes. The first news arrives about one minute after the start.

| What | Memory |
|---|---|
| All parts, after the start | about 1.4 GB |
| All parts, while 4,000 articles arrive at once | about 1.5 GB |
| All builds at the same time | about 3 GB, with 4 CPUs |

The images and the build cache need about 13 GB of disk.

## On a server (VPS)

Do the same steps on the server. The ports are closed for others, so open them through SSH from your own computer, and keep this command running:

```bash
ssh -L 8080:localhost:8080 -L 8180:localhost:8180 user@server
```

Now <http://localhost:8080> on your own computer is the app on the server. Both port numbers must be the same on both sides, because the sign-in uses these addresses.

## Made-up or real news

The setting `COMPOSE_PROFILES` in `.env` chooses the news.

| Value | News |
|---|---|
| `demo` | From a made-up website in the container `demo-website`. The scrapers have no internet. A Bola gets a new article every 5 minutes. A link to the newspaper leads to a page that does not exist |
| `live` | From the real websites that are approved in [SOURCES.md](../docs/SOURCES.md), for all 18 clubs. The first news takes some minutes, because the scraper waits 5 seconds between two pages |

Delete the made-up news before you change to `live`. **This also deletes all accounts and saved news:**

```bash
docker compose --profile "*" down --volumes
```

The part `--profile "*"` matters: without it, scrapers of the other kind of news can keep running. Then change `.env`, and do the steps in "Start" again, without `./new-env.sh`. Never run `live` on two computers at the same time, because the websites would get twice as many requests.

## Look inside

```bash
docker compose ps                              # state of each part
docker compose logs -f middleware              # what one part does
docker compose exec postgres psql -U postgres news -c "SELECT id, status, title FROM articles"
docker compose stop normalizer                 # stop one part, and see what happens
docker compose start normalizer
docker compose down                            # stop everything, and keep the data. Do this before you change COMPOSE_PROFILES
```

The admin page of Keycloak is <http://localhost:8180/admin>. The name is `admin`, and the password is `KEYCLOAK_ADMIN_PASSWORD` in `.env`. This first admin account has no 2FA. Before the port is ever open for others, replace it as in [keycloak](../backend/keycloak/README.md).

## Good to know

- The databases and Keycloak read their passwords and addresses only at the first start. To change one later, delete the data first, with the `down --volumes` command above.
- Google sign-in does not work until you set it up, see [keycloak](../backend/keycloak/README.md). The button is there, but it leads to an error page of Google.
- The jobs `database-reader` and `storage-reader` end after some seconds. That is right.
- `add-user.sh` uses the first admin account of Keycloak. When you delete that account, add users in the admin page.
- There are no backups.

## Tests

[TESTS.md](TESTS.md) lists the end-to-end tests in plain words. You need [uv](https://docs.astral.sh/uv/).

```bash
uv run ruff check .
uv run ruff format --check .
uv run mypy demo setup e2e live tests
uv run pytest                               # the setup and the scripts, some seconds

docker compose build                        # after ./new-env.sh
uv run playwright install chromium          # one time
uv run pytest e2e                           # everything together, about 5 minutes
```

## A run with real news

The workflow "Live run" on GitHub starts all parts, reads real news, looks at the app as a user, and lists what went wrong. It runs only when someone starts it, or adds the label `live-check` to a pull request. The normal run reads two clubs. Its output has numbers and names of HTML elements, and never a title or text, because everybody can read it.

```bash
export PYTHONPATH=e2e
uv run python live/run.py --made-up --checks 1        # try the script, without the internet
uv run python live/run.py --clubs benfica arouca      # real requests, about 15 minutes
```

It uses its own containers and data, and deletes them at the end. Stop your own `live` app first, because the websites would get twice as many requests.
