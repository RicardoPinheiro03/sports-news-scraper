"""Keep messages inside one component, and make agent names show the component."""

from typing import Any

from common import ORCHESTRATORS, component_of, run


def check(event: dict[str, Any]) -> str | None:
    tool_input = event["tool_input"]
    if event["tool_name"] == "Agent":
        # The name is the address for messages, so it must show the component.
        component = component_of(tool_input.get("subagent_type") or "")
        name = tool_input.get("name") or ""
        if component and name and not name.startswith(f"{component}-"):
            return f"the name of this agent must start with {component}-."
        return None

    component = component_of(event.get("agent_type") or "")
    if component is None:
        return None
    to = str(tool_input.get("to") or "")
    if to.startswith(f"{component}-") or to in (*ORCHESTRATORS, "main"):
        return None
    return f"send messages only to {component}- agents, by name, or to an orchestrator."


run(check)
