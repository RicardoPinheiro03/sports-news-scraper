"""Made-up versions of www.abola.pt and www.record.pt, for a network without internet.

The pages have the same layout as the real ones, so the real scraper can read them. All news is
invented. A few articles are always there, and each 5 minutes A Bola gets one more.
"""

import html
import json
import ssl
import subprocess
import sys
import time
import urllib.request
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import quote

ABOLA, RECORD = "www.abola.pt", "www.record.pt"
CLUBS = {
    ABOLA: {
        "benfica": "/futebol/benfica-450",
        "porto": "/futebol/fc-porto-451",
        "sporting": "/futebol/sporting-448",
    },
    RECORD: {
        "benfica": "/futebol/futebol-nacional/liga-betclic/benfica",
        "braga": "/futebol/futebol-nacional/liga-betclic/sp--braga",
    },
}
LATEST = {ABOLA: "/ultimas-noticias", RECORD: "/futebol/futebol-nacional/liga-betclic"}
SLOT = 300
"""Seconds between two new articles."""
SHOWN_SLOTS = 3


@dataclass(frozen=True)
class Article:
    host: str
    path: str
    title: str
    """As it is in the page, so it can have mistakes that the normalizer must repair."""
    clubs: tuple[str, ...]
    published: str
    text: str = ""
    """HTML. Empty for a premium article."""


FIXED = (
    Article(
        ABOLA,
        "/noticias/dragoes-e-aguias-empatam-1001",
        "Notícia inventada:&nbsp;águias e  dragões empatam",
        ("benfica", "porto"),
        "2026-12-20T21:15:00+00:00",
        "<p>O jogo inventado acabou com um empate, 1&ndash;1.</p>"
        "<script>document.title = 'script escondido'</script>"
        "<h2>Uma segunda parte melhor</h2>"
        "<p>Os dois golos chegaram depois do intervalo.</p>"
        '<div class="advertisement">Publicidade inventada: compre já!</div>'
        "<blockquote>Foi um jogo que nunca existiu.</blockquote>"
        '<p>Leia também: <a href="/noticias/outra-9">Outra notícia</a></p>'
        "<ul><li>Golo aos 60 minutos</li><li>Golo aos 75 minutos</li></ul>",
    ),
    Article(
        ABOLA,
        "/noticias/entrevista-premium-1002",
        "Notícia inventada: entrevista só para assinantes",
        ("sporting",),
        "2026-12-21T09:00:00+00:00",
    ),
    Article(
        ABOLA,
        "/noticias/leoes-treinam-1003",
        "Notícia inventada: leões treinam à porta fechada",
        ("sporting",),
        "2026-12-21T17:30:00+00:00",
        "<p>O treino inventado durou noventa minutos.</p><p>Amanhã há mais.</p>",
    ),
    Article(
        RECORD,
        "/futebol/futebol-nacional/liga-betclic/sp--braga/detalhe/guerreiros-vencem-fora",
        "Notícia inventada: guerreiros vencem fora",
        ("braga",),
        "2026-12-22T22:05:00+00:00",
        "<p>Os adeptos inventados fizeram a festa.</p>",
    ),
    Article(
        RECORD,
        "/futebol/futebol-nacional/liga-betclic/benfica/detalhe/reforco-chega-em-janeiro",
        "Notícia inventada: reforço chega em janeiro",
        ("benfica",),
        "2026-12-23T11:45:00+00:00",
        "<p>O jogador inventado assina por três épocas.</p>",
    ),
)


def articles(host: str, now: float) -> list[Article]:
    """The newest one is first."""
    result = [article for article in FIXED if article.host == host]
    if host == ABOLA:
        # The time decides everything, so a restart of the website changes nothing.
        last = int(now) // SLOT
        result += [_timed(slot) for slot in range(last - SHOWN_SLOTS + 1, last + 1)]
    return sorted(result, key=lambda article: article.published, reverse=True)


def _timed(slot: int) -> Article:
    clubs = tuple(CLUBS[ABOLA])
    club = clubs[slot % len(clubs)]
    time_of_day = datetime.fromtimestamp(slot * SLOT, UTC)
    return Article(
        ABOLA,
        f"/noticias/nota-inventada-{slot}",
        f"Notícia inventada n.º {slot}",
        (club,),
        time_of_day.isoformat(),
        f"<p>Esta notícia de teste apareceu às {time_of_day:%H:%M} UTC.</p>",
    )


def page(host: str, path: str, now: float) -> str | None:
    if host not in CLUBS:
        return None
    if path == "/robots.txt":
        return "User-agent: *\nDisallow: /admin\n"
    news = articles(host, now)
    if path == LATEST[host]:
        return _list(host, news)
    for club, address in CLUBS[host].items():
        if path == address:
            return _list(host, [article for article in news if club in article.clubs])
    return next((_article(article) for article in news if article.path == path), None)


def _list(host: str, news: list[Article]) -> str:
    links = [f'<a href="{quote(article.path)}">{article.title}</a>' for article in news]
    if host == RECORD:
        links = [f'<article class="destaques"><h2>{link}</h2></article>' for link in links]
    return f"<!doctype html><html><body><main>{''.join(links)}</main></body></html>"


def _article(article: Article) -> str:
    data = {
        "@type": "NewsArticle",
        "headline": html.unescape(article.title),
        "datePublished": article.published,
        "isAccessibleForFree": bool(article.text),
    }
    attribute = 'id="article_body"' if article.host == ABOLA else 'class="news-content"'
    text = article.text or "<p>Só para assinantes.</p>"
    return (
        '<!doctype html><html><head><script type="application/ld+json">'
        f"{json.dumps(data, ensure_ascii=False)}</script></head>"
        f"<body><main><section {attribute}>{text}</section></main></body></html>"
    )


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"  # Keeps the connection open.
    clock: Callable[[], float] = staticmethod(time.time)

    def do_GET(self) -> None:
        host = self.headers.get("Host", "")
        text = page(host, self.path, self.clock())
        body = (text or "").encode()
        self.send_response(404 if text is None else 200)
        kind = "plain" if self.path == "/robots.txt" else "html"
        self.send_header("Content-Type", f"text/{kind}; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format: str, *args: object) -> None:
        if self.client_address[0] != "127.0.0.1":  # Not the health check.
            print(f"{self.headers.get('Host')} {self.path}", flush=True)


def make_certificate(folder: Path) -> None:
    """The scrapers trust this certificate. An old one stays, because they read it only once."""
    if (folder / "cert.pem").exists():
        return
    names = ",".join(f"DNS:{host}" for host in CLUBS)
    subprocess.run(  # noqa: S603 - fixed command
        ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "3650",  # noqa: S607
         "-subj", "/CN=demo-website", "-addext", f"subjectAltName={names}",
         "-keyout", str(folder / "key.pem"), "-out", str(folder / "new.pem")],
        check=True,
        capture_output=True,
    )  # fmt: skip
    # Last, so that a certificate without a key never counts as finished.
    (folder / "new.pem").rename(folder / "cert.pem")


def is_healthy() -> bool:
    context = ssl._create_unverified_context()  # noqa: S323 - it asks only itself
    request = urllib.request.Request("https://127.0.0.1/robots.txt", headers={"Host": ABOLA})  # noqa: S310
    try:
        with urllib.request.urlopen(request, timeout=3, context=context) as answer:  # noqa: S310
            return bool(answer.status == 200)
    except OSError:
        return False


def serve(folder: Path) -> None:
    make_certificate(folder)
    server = ThreadingHTTPServer(("0.0.0.0", 443), Handler)  # noqa: S104 - only in a container
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(folder / "cert.pem", folder / "key.pem")
    server.socket = context.wrap_socket(server.socket, server_side=True)
    print("ready", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    if sys.argv[1:] == ["health"]:
        sys.exit(0 if is_healthy() else 1)
    serve(Path(sys.argv[1]))
