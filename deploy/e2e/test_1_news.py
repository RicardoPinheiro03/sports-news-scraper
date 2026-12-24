"""The way of the news, from the newspaper website to the app."""

import json

from app import APP_URL, App, Reader, news, wait_for
from playwright.sync_api import Page, expect

DERBY = "Notícia inventada: águias e dragões empatam"
PREMIUM = "Notícia inventada: entrevista só para assinantes"

BROKEN = """
import os, pika
connection = pika.BlockingConnection(pika.URLParameters(os.environ["SPORTS_NEWS_RABBITMQ_URL"]))
connection.channel().basic_publish("news", "article.abola", b"{not json")
connection.close()
"""


def test_news_travels_from_the_website_to_the_app(reader: Reader) -> None:
    found = reader.wait_for_title(DERBY, seconds=180)
    assert found["newspaper"] == "A Bola"
    assert found["url"] == "https://www.abola.pt/noticias/dragoes-e-aguias-empatam-1001"
    assert found["publishedAt"] == "2026-12-20T21:15:00Z"
    # It is on the page of both clubs, and it is still one article.
    assert found["clubs"] == ["benfica", "porto"]
    assert len(reader.titled(DERBY)) == 1
    reader.wait_for_title("Notícia inventada: guerreiros vencem fora", seconds=180)  # Record.


def test_text_is_clean_and_complete(reader: Reader) -> None:
    article = reader.wait_for_title(DERBY, seconds=180)
    assert reader.get(f"/api/v1/articles/{article['id']}")["content"] == [
        {"type": "paragraph", "text": "O jogo inventado acabou com um empate, 1–1."},
        {"type": "subheading", "text": "Uma segunda parte melhor"},
        {"type": "paragraph", "text": "Os dois golos chegaram depois do intervalo."},
        {"type": "quote", "text": "Foi um jogo que nunca existiu."},
        {
            "type": "list",
            "ordered": False,
            "items": ["Golo aos 60 minutos", "Golo aos 75 minutos"],
        },
    ]


def test_premium_article_has_only_a_title(reader: Reader) -> None:
    article = reader.wait_for_title(PREMIUM, seconds=180)
    assert (article["isPremium"], article["opensIn"]) == (True, "newspaper")
    assert reader.get(f"/api/v1/articles/{article['id']}")["content"] is None


def test_app_knows_when_each_website_was_checked(reader: Reader) -> None:
    def both_are_good() -> bool:
        websites = reader.get("/api/v1/websites")["websites"]
        return [(site["id"], site["ok"]) for site in websites] == [
            ("abola", True),
            ("record", True),
        ]

    wait_for("a good check of both websites", both_are_good, seconds=180)


def test_filters_show_only_the_right_news(app: App, reader: Reader, number: str) -> None:
    app.publish(news(number, title_raw="Goleada de teste", tags=["braga"]))
    found = reader.wait_for_title("Goleada de teste")
    expected = {
        "club=braga": True,
        "club=porto": False,
        "league=primeira-liga": True,
        "newspaper=A%20Bola": True,
        "newspaper=Record": False,
        "q=goleada": True,
        "q=empate": False,
    }
    for query, is_there in expected.items():
        assert (found["id"] in [a["id"] for a in reader.articles(query)]) is is_there, query


def test_same_article_twice_is_one_article(app: App, reader: Reader, number: str) -> None:
    article = news(number)
    app.publish(article, article, {**article, "tags": ["porto"]})

    def has_both_clubs() -> bool:
        return [a["clubs"] for a in reader.titled(article["title_raw"])] == [["benfica", "porto"]]

    wait_for("one article with both clubs", has_both_clubs)


def test_changed_article_replaces_the_old_one(app: App, reader: Reader, number: str) -> None:
    app.publish(news(number))
    old = reader.wait_for_title(f"Notícia de teste {number}")
    app.publish(news(number, title_raw="Título corrigido", content_raw="<p>Texto novo.</p>"))
    new = reader.wait_for_title("Título corrigido")
    assert new["id"] == old["id"]
    assert reader.titled(old["title"]) == []
    content = reader.get(f"/api/v1/articles/{new['id']}")["content"]
    assert content == [{"type": "paragraph", "text": "Texto novo."}]


def test_unreadable_message_does_not_block_the_news(app: App, reader: Reader, number: str) -> None:
    app.in_scraper(BROKEN)
    app.publish(news(number))
    reader.wait_for_title(f"Notícia de teste {number}")
    queues = app.compose(
        "exec", "-T", "rabbitmq", "rabbitmqctl", "-q", "list_queues", "name", "messages",
        "--formatter", "json",
    )  # fmt: skip
    assert {"name": "failed", "messages": 1} in json.loads(queues)


def test_live_message_arrives_in_an_open_browser(app: App, page: Page, number: str) -> None:
    page.goto(APP_URL)
    page.evaluate(
        """() => {
          window.seen = [];
          const live = new EventSource('/api/v1/articles/live');
          live.addEventListener('ready', () => seen.push('ready'));
          live.addEventListener('new', (event) => seen.push(JSON.parse(event.data).title));
        }"""
    )
    # Not wait_for_function: it uses eval, and the rules of the page forbid that.
    wait_for("the open stream", lambda: "ready" in page.evaluate("seen"))
    title = f"Notícia de teste {number}"
    app.publish(news(number))
    wait_for("the live message", lambda: title in page.evaluate("seen"))
    page.reload()
    expect(page.get_by_role("link", name=title)).to_be_visible()
