"""Compares the text of an article before and after the cleaning, and describes the result.

GitHub shows the output to everybody. So it has only numbers and the names of HTML elements,
never a word of a title or of an article.
"""

import re
import unicodedata
from collections import Counter, defaultdict
from collections.abc import Iterable, Iterator
from dataclasses import dataclass, field
from statistics import median
from typing import Any

from lxml import html

BLOCKS = re.compile(
    "address|article|aside|blockquote|dd|details|div|dl|dt|fieldset|figcaption|figure|footer|form"
    "|h[1-6]|header|hr|li|main|nav|ol|p|pre|section|table|tbody|td|tfoot|th|thead|tr|ul"
)
HTML_TAGS = re.compile(BLOCKS.pattern + "|a|abbr|b|cite|em|font|i|label|small|span|strong|u")
# Our own list of words that are often around an article, but not in it.
PHRASES = (
    "leia tambem", "leia ainda", "ler mais", "veja tambem", "saiba mais", "noticia relacionada",
    "publicidade", "newsletter", "subscreva", "assine", "assinante", "partilhar", "comentarios",
    "whatsapp", "google", "facebook", "instagram", "siga-nos", "siga o", "canal", "clique aqui",
    "podcast", "em atualizacao", "foto:", "fotos:", "video:", "veja o video", "por record",
    "a bola tv", "cookies", "javascript", "continua a ler", "exclusivo",
)  # fmt: skip
MIN_ARTICLES = 3
"""A text or a name in this many articles belongs to the website, not to one article."""


@dataclass(frozen=True)
class Piece:
    """The text between two block edges."""

    chain: tuple[tuple[str, ...], ...]
    """The elements around it, the outer one first. Each has its tag, its id and its classes."""
    text: str
    only_link: bool

    @property
    def words(self) -> int:
        return len(self.text.split())


@dataclass(frozen=True)
class Text:
    """One article. `raw` is the HTML from the scraper, `blocks` is what the app shows."""

    raw: str
    blocks: list[dict[str, Any]]


@dataclass
class _Place:
    articles: set[int] = field(default_factory=set)
    pieces: int = 0
    words: int = 0
    kept: int = 0
    links: int = 0
    last: int = 0
    phrases: Counter[str] = field(default_factory=Counter)


def pieces(raw: str) -> list[Piece]:
    """All text of the page part, in order."""
    found: list[Piece] = []
    run: list[tuple[str, bool]] = []

    def close(element: html.HtmlElement) -> None:
        text = " ".join("".join(part for part, _ in run).split())
        if letters(text):
            only_link = all(linked for part, linked in run if letters(part))
            found.append(Piece(_chain(element), text, only_link))
        run.clear()

    def read(element: html.HtmlElement, block: html.HtmlElement, linked: bool) -> None:
        run.append((element.text or "", linked))
        for child in element:
            if not isinstance(child.tag, str):
                pass
            elif BLOCKS.fullmatch(child.tag):
                close(block)
                read(child, child, linked)
                close(child)
            else:
                if child.tag == "br":
                    run.append((" ", linked))
                read(child, block, linked or child.tag == "a")
            run.append((child.tail or "", linked))

    root = html.fragment_fromstring(raw, create_parent="div")
    read(root, root, False)
    close(root)
    return found


def _chain(element: html.HtmlElement) -> tuple[tuple[str, ...], ...]:
    chain = [element, *element.iterancestors()][:-1]  # Without the parent that we made.
    return tuple(_names(e) for e in reversed(chain[:4]))


def _names(element: html.HtmlElement) -> tuple[str, ...]:
    names = [f"#{element.get('id')}"] if element.get("id") else []
    names += [f".{name}" for name in element.get("class", "").split()[:3]]
    tag = element.tag if HTML_TAGS.fullmatch(element.tag) else "?"
    return (tag, *(re.sub(r"[^\w.#/:-]", "", re.sub(r"\d+", "N", name))[:40] for name in names))


def _common_names(articles: Iterable[list[Piece]]) -> set[str]:
    """An id or a class of only one article can be made from its title."""
    found = Counter(
        name
        for pieces_of_one in articles
        for name in {n for piece in pieces_of_one for names in piece.chain for n in names[1:]}
    )
    return {name for name, count in found.items() if count >= MIN_ARTICLES}


def _place_name(piece: Piece, common: set[str]) -> str:
    elements = [
        tag + "".join(name if name in common else f"{name[0]}*" for name in names)
        for tag, *names in piece.chain
    ]
    return " > ".join(elements) or "(no element)"


def letters(text: str) -> str:
    """Only the words, with a space around each. A repaired space or sign makes no difference."""
    words = re.findall(r"\w+", unicodedata.normalize("NFKC", text).lower())
    return f" {' '.join(words)} " if words else ""


def _folded(text: str) -> str:
    plain = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.combining(c))
    return " ".join(plain.lower().split())


def block_text(block: dict[str, Any]) -> str:
    return " ".join(block["items"]) if block["type"] == "list" else str(block["text"])


def describe(texts: Iterable[Text]) -> Iterator[str]:
    """Where the text was on the pages of one website, and how much of it the app shows."""
    texts = list(texts)
    if not texts:
        yield "no article with text"
        return
    yield from _describe_blocks(texts)

    places: dict[str, _Place] = defaultdict(_Place)
    same: dict[str, dict[int, tuple[Piece, bool]]] = defaultdict(dict)
    found_pieces = [pieces(text.raw) for text in texts]
    common = _common_names(found_pieces)
    for number, text in enumerate(texts):
        clean = letters(" ".join(block_text(block) for block in text.blocks))
        for index, piece in enumerate(found_pieces[number], start=1):
            is_kept = letters(piece.text) in clean
            place = places[_place_name(piece, common)]
            place.articles.add(number)
            place.pieces += 1
            place.words += piece.words
            place.kept += is_kept
            place.links += piece.only_link
            place.last += index == len(found_pieces[number])
            place.phrases.update(phrase for phrase in PHRASES if phrase in _folded(piece.text))
            # "3 photos" and "5 photos" are the same text of the website.
            same[re.sub(r"\d+", "0", letters(piece.text))][number] = (piece, is_kept)

    yield "places with text (articles, pieces, words, shown in the app, only a link, at the end):"
    for name, place in sorted(places.items(), key=lambda item: -len(item[1].articles)):
        words = ", ".join(f"{phrase!r} {count}" for phrase, count in place.phrases.most_common(5))
        yield (
            f"  {len(place.articles):4} {place.pieces:5} {place.words:6} {place.kept:5} "
            f"{place.links:5} {place.last:5}  {name}{f'  [{words}]' if words else ''}"
        )

    yield f"the same text in at least {MIN_ARTICLES} articles (articles, words, shown in the app):"
    for found in sorted(same.values(), key=len, reverse=True):
        if len(found) >= MIN_ARTICLES:
            piece = next(iter(found.values()))[0]
            shown = sum(is_kept for _, is_kept in found.values())
            link = ", only a link" if piece.only_link else ""
            yield f"  {len(found):4} {piece.words:4} {shown:4}  {_place_name(piece, common)}{link}"


def _describe_blocks(texts: list[Text]) -> Iterator[str]:
    kinds = Counter(block["type"] for text in texts for block in text.blocks)
    words = [sum(len(block_text(b).split()) for b in text.blocks) for text in texts]
    yield f"articles with text: {len(texts)}"
    yield "parts: " + ", ".join(f"{kind} {count}" for kind, count in sorted(kinds.items()))
    yield (
        f"words in an article: smallest {min(words)}, middle {median(words):.0f}, "
        f"largest {max(words)}; {sum(n < 30 for n in words)} articles have fewer than 30"
    )
    phrases: Counter[str] = Counter()
    short: Counter[str] = Counter()
    for text in texts:
        for block in text.blocks:
            shown = _folded(block_text(block))
            for phrase in PHRASES:
                if phrase in shown:
                    phrases[phrase] += 1
                    short[phrase] += len(shown.split()) <= 15
    yield "words of a website in the app (parts, of them short parts): " + (
        ", ".join(f"{phrase!r} {n} ({short[phrase]})" for phrase, n in phrases.most_common())
        or "none"
    )
    strange = sum(
        bool(re.search(r"�|Ã[\u0080-\u00bf‰“‡š]|&\w+;|</?\w+[ >]", block_text(b)))
        for t in texts
        for b in t.blocks
    )
    yield f"parts with broken letters or HTML: {strange}"
