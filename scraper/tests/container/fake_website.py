"""A made-up www.abola.pt over HTTPS. It runs in its own container, on a network with no way out.

It writes one line for each new connection and one for each request.
"""

import ssl
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BOTH_CLUBS = "/noticias/jogo-inventado-1"
ONE_CLUB = "/noticias/treino-inventado-2"
TITLES = {BOTH_CLUBS: "Notícia inventada: Benfica e Porto", ONE_CLUB: "Treino à porta fechada"}
LISTS = {
    "/ultimas-noticias": [ONE_CLUB, BOTH_CLUBS],
    "/futebol/benfica-450": [ONE_CLUB, BOTH_CLUBS],
    "/futebol/fc-porto-451": [BOTH_CLUBS],
}


def page(path: str) -> str | None:
    if path == "/robots.txt":
        return "User-agent: *\nDisallow: /admin\n"
    if path in LISTS:
        links = "".join(f'<a href="{url}">{TITLES[url]}</a>' for url in LISTS[path])
        return f"<html><body><main>{links}</main></body></html>"
    if path in TITLES:
        return (
            '<html><head><script type="application/ld+json">'
            f'{{"@type": "NewsArticle", "headline": "{TITLES[path]}",'
            ' "datePublished": "2026-12-24T10:00:00", "isAccessibleForFree": true}'
            '</script></head><body><main><section id="article_body">'
            "<p>Texto inventado.</p></section></main></body></html>"
        )
    return None


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"  # Keeps the connection open.

    def setup(self) -> None:
        super().setup()
        print("connection", flush=True)

    def do_GET(self) -> None:
        print(f"request {self.path}", flush=True)
        text = page(self.path)
        body = (text or "").encode()
        self.send_response(404 if text is None else 200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, format: str, *args: object) -> None:
        pass


def main() -> None:
    server = ThreadingHTTPServer(("0.0.0.0", 443), Handler)  # noqa: S104 - only in a container
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain("/fake/cert.pem", "/fake/key.pem")
    server.socket = context.wrap_socket(server.socket, server_side=True)
    print("ready", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
