# Run everything together

Starts all parts of the app on one computer with Docker Compose, to try them out. Normally, only this computer can open the app. To open it for the internet, see "Open it for the internet". Run all commands in this folder.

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

## Open it for the internet

This public mode adds HTTPS. Only the web server is open, on the ports 80 and 443. Everybody can then see the sign-in page, but only the accounts that you add can read the news, unless you open it, see below.

**You need** a server with a public address and free ports 80 and 443, and two different names that lead to it: one for the app and one for the sign-in. They can be names of your own domain or free ones from [DuckDNS](https://www.duckdns.org/). Without any registration, [sslip.io](https://sslip.io/) gives names with the address inside: for 203.0.113.5, use `news.203-0-113-5.sslip.io` and `login.203-0-113-5.sslip.io`.

Keycloak saves the names at the first start. If the app already ran on this server, get the newest version and delete the old data first. **This also deletes all accounts and saved news:**

```bash
git pull
docker compose --profile "*" down --volumes
rm .env
```

Then start it, with your own two names:

```bash
./new-env.sh --public news.203-0-113-5.sslip.io login.203-0-113-5.sslip.io
docker compose up -d --build --wait
./admin-address.sh                    # one time, for the admin pages
./add-user.sh ana
```

Open `https://` and your app name. The certificates come from Let's Encrypt in the first minute. If the browser shows a warning, read `docker compose logs web`.

- **Before other people use it:** read "Before a public launch" in [SECURITY.md](../SECURITY.md). Still open are a limit for the number of requests, backups, and that a stranger who knows a username can block its sign-in for some minutes with wrong passwords.
- **Admin pages:** they are closed for the internet. Run `ssh -L 8180:localhost:8180 user@server` on your own computer, and open <http://localhost:8180/admin>.
- **Do this soon:** make your own admin account with 2FA, and delete the first one, as in [keycloak](../backend/keycloak/README.md). `add-user.sh` and `admin-address.sh` need the first one, so run them before. Later, add users in the admin pages.
- **Firewall:** Docker opens its ports past `ufw`. That is right for 80 and 443, and all other parts have no open port. Keep the SSH port open, and use a key and no password for it.
- **Without a sign-in:** see "Open the news to everybody" below.
- **Certificates** are in the volume `certificates`. Let's Encrypt gives only a few for the same names each week, so don't delete the volumes again and again.

## Open the news to everybody

Without this step, only your accounts can read the news. For a demonstration, you can open the made-up news. Everybody with the address can then read it. The button "Entrar" is then hidden. You can still sign in at `/oauth2/authorization/keycloak` of your app address.

In `.env`, add `:compose.open.yaml` to the end of the line `COMPOSE_FILE`. If there is no such line, add `COMPOSE_FILE=compose.yaml:compose.open.yaml`. Then run:

```bash
docker compose up -d --build --wait
```

To close the news again, take `:compose.open.yaml` out and run the same command. The accounts and the saved news stay. Use this only with made-up news. The scrapers of the real websites do not start in this mode. If they ever ran here, first delete the data as in the next section, because their articles would be open too.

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

The part `--profile "*"` matters: without it, scrapers of the other kind of news can keep running. Then change `.env`, and do the steps in "Start" again, without `./new-env.sh`. In the public mode, also run `./admin-address.sh` again. Never run `live` on two computers at the same time, because the websites would get twice as many requests.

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
uv run python live/run.py --running                   # describe the app that runs in this folder
```

The last command only reads. The others use their own containers and data, and delete them at the end. Stop your own `live` app first, because the websites would get twice as many requests.
