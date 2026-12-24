"""Reads robots.txt (RFC 9309).

`urllib.robotparser` in Python 3.13 does not understand `*` and `$` in paths, and A Bola uses
such rules to close query parameters.
"""

import re
import string
from dataclasses import dataclass, field
from urllib.parse import quote, urlsplit

_UNRESERVED = string.ascii_letters + string.digits + "-._~"
_MAX_DELAY = 24 * 3600.0


@dataclass
class _Group:
    agents: list[str] = field(default_factory=list)
    rules: list[tuple[bool, str]] = field(default_factory=list)
    delay: float = 0.0


class Robots:
    def __init__(self, text: str, agent: str) -> None:
        groups = _parse(text)
        agent = _product(agent)
        chosen = [g for g in groups if agent in g.agents] or [g for g in groups if "*" in g.agents]
        self._rules = [rule for group in chosen for rule in group.rules]
        self.crawl_delay = max((group.delay for group in chosen), default=0.0)

    def allows(self, url: str) -> bool:
        parts = urlsplit(url)
        target = (parts.path or "/") + (f"?{parts.query}" if parts.query else "")
        # The longest matching rule wins. If two are equal, "allow" wins.
        matches = [(len(path), allow) for allow, path in self._rules if _matches(path, target)]
        return max(matches, default=(0, True))[1]


def _matches(rule: str, target: str) -> bool:
    """Find the parts between the `*` in order. A regular expression can be extremely slow here."""
    to_the_end = rule.endswith("$")
    first, *others = _normal(rule.removesuffix("$")).split("*")
    target = _normal(target)
    if not target.startswith(first):
        return False
    position = len(first)
    if not others:
        return not to_the_end or position == len(target)
    for part in others[:-1]:
        found = target.find(part, position)
        if found < 0:
            return False
        position = found + len(part)
    if to_the_end:
        return target.endswith(others[-1]) and len(target) - len(others[-1]) >= position
    return target.find(others[-1], position) >= 0


def _normal(path: str) -> str:
    """Write the same character always in the same way: `%61` is `a`, and `í` is `%C3%AD`."""

    def decode(match: re.Match[str]) -> str:
        character = chr(int(match[1], 16))
        return character if character in _UNRESERVED else match[0].upper()

    return re.sub("%([0-9a-fA-F]{2})", decode, quote(path, safe=string.punctuation))


def _product(agent: str) -> str:
    """The name without the version: `Name/0.1` is `name`."""
    return agent.partition("/")[0].strip().lower()


def _parse(text: str) -> list[_Group]:
    groups: list[_Group] = []
    in_header = False
    for line in text.removeprefix("\ufeff").splitlines():
        key, separator, value = line.partition("#")[0].partition(":")
        key, value = key.strip().lower(), value.strip()
        if not separator:
            continue
        if key == "user-agent":
            if not in_header:
                groups.append(_Group())
            groups[-1].agents.append(_product(value))
            in_header = True
        elif key in {"allow", "disallow", "crawl-delay"}:
            in_header = False
            if not groups or not value:
                continue
            if key == "crawl-delay":
                if re.fullmatch(r"\d+(\.\d+)?", value):
                    groups[-1].delay = min(float(value), _MAX_DELAY)
            else:
                groups[-1].rules.append((key == "allow", value))
    return groups
