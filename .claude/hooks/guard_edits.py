"""Block edits outside the folder of the agent's component."""

from pathlib import Path
from typing import Any

from common import component_of, run


def check(event: dict[str, Any]) -> str | None:
    agent = event.get("agent_type") or ""
    component = component_of(agent)
    if component is None and agent not in ("build-orchestrator", "review-orchestrator"):
        return None

    tool_input = event["tool_input"]
    root = Path(__file__).resolve().parents[2]
    target = tool_input.get("file_path") or tool_input["notebook_path"]
    path = (Path(event["cwd"]) / target).resolve()
    if not path.is_relative_to(root):
        return f"{path} is outside the repo."
    parts = path.relative_to(root).parts

    if agent == "review-orchestrator" or agent.endswith("-reviewer"):
        return "reviewers do not change files. Report the problem instead."
    if component is not None:
        if parts[0] != component:
            return f"{agent} can only change files in {component}/. Report what you need instead."
        return None
    allowed = parts[0] == "contracts" or parts in (("ROADMAP.md",), ("docs", "agent-log.md"))
    if not allowed:
        return "the build orchestrator changes only contracts/, ROADMAP.md and docs/agent-log.md."
    return None


run(check)
