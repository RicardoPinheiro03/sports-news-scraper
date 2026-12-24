"""Shared parts of the agent team hooks.

An agent type such as "scraper-builder" belongs to the component "scraper",
and the component's files are in the folder with the same name.
"""

import json
import re
import sys
from collections.abc import Callable
from typing import Any

ORCHESTRATORS = ("build-orchestrator", "review-orchestrator")
_COMPONENT_AGENT = re.compile(r"([a-z0-9-]+)-(?:builder|reviewer)")


def component_of(agent_type: str) -> str | None:
    """Return the component of a builder or reviewer, or None for other agents."""
    match = _COMPONENT_AGENT.fullmatch(agent_type)
    return match.group(1) if match else None


def run(check: Callable[[dict[str, Any]], str | None]) -> None:
    """Read the hook input and block the call when the check returns a reason."""
    try:
        reason = check(json.load(sys.stdin))
    except Exception as error:  # A broken hook must block, not let the call pass.
        reason = f"the hook failed: {error!r}"
    if reason:
        print(f"Blocked: {reason}", file=sys.stderr)
        sys.exit(2)
