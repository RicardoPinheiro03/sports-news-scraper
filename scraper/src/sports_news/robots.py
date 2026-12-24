"""Reads robots.txt (RFC 9309).

`urllib.robotparser` in Python 3.13 does not understand `*` and `$` in paths, and A Bola uses
such rules to close query parameters.
"""

import re
from dataclasses import dataclass, field
from urllib.parse import urlsplit


@dataclass
class _Group:
    agents: list[str] = field(default_factory=list)
    rules: list[tuple[bool, str]] = field(default_factory=list)
    delay: float = 0.0


class Robots:
    def __init__(self, text: str, agent: str) -> None:
        groups = _parse(text)
        agent = agent.lower()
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
    end = "$" if rule.endswith("$") else ""
    pattern = ".*".join(re.escape(part) for part in rule.removesuffix("$").split("*"))
    return re.match(pattern + end, target) is not None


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
            groups[-1].agents.append(value.lower())
            in_header = True
        elif key in {"allow", "disallow", "crawl-delay"}:
            in_header = False
            if not groups or not value:
                continue
            if key == "crawl-delay":
                if re.fullmatch(r"\d+(\.\d+)?", value):
                    groups[-1].delay = float(value)
            else:
                groups[-1].rules.append((key == "allow", value))
    return groups
