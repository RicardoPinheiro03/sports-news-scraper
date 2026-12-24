"""Run each hook as Claude Code does: JSON on the input, exit code 2 to block."""

import json
import subprocess
import sys
import unittest
from pathlib import Path

HOOKS = Path(__file__).resolve().parent
ROOT = HOOKS.parents[1]


def blocked(hook: str, text: str) -> bool:
    """Run the hook and tell if it blocked the call. Any other error fails the test."""
    result = subprocess.run(
        [sys.executable, str(HOOKS / hook)], input=text, capture_output=True, text=True
    )
    if result.returncode not in (0, 2):
        raise AssertionError(result.stderr)
    return result.returncode == 2


def edit_blocked(agent: str, path: str) -> bool:
    event = {"cwd": str(ROOT), "agent_type": agent, "tool_input": {"file_path": path}}
    return blocked("guard_edits.py", json.dumps(event))


def message_blocked(agent: str, to: str) -> bool:
    event = {"agent_type": agent, "tool_name": "SendMessage", "tool_input": {"to": to}}
    return blocked("guard_messages.py", json.dumps(event))


def start_blocked(agent_type: str, name: str) -> bool:
    event = {"tool_name": "Agent", "tool_input": {"subagent_type": agent_type, "name": name}}
    return blocked("guard_messages.py", json.dumps(event))


class GuardEditsTest(unittest.TestCase):
    def check(self, expected: bool, agent: str, paths: list[str]) -> None:
        for path in paths:
            with self.subTest(agent=agent, path=path):
                self.assertEqual(edit_blocked(agent, path), expected)

    def test_builder_edits_only_its_component(self) -> None:
        self.check(False, "scraper-builder", ["scraper/a.py", f"{ROOT}/scraper/src/a.py"])
        self.check(
            True,
            "scraper-builder",
            ["middleware/a.go", "scraper/../AGENTS.md", "contracts/a.json", "scraper-x/a", "/etc/x"],
        )

    def test_reviewers_edit_nothing(self) -> None:
        self.check(True, "scraper-reviewer", ["scraper/a.py"])
        self.check(True, "review-orchestrator", ["ROADMAP.md"])

    def test_build_orchestrator_edits_only_shared_files(self) -> None:
        self.check(False, "build-orchestrator", ["contracts/a", "ROADMAP.md", "docs/agent-log.md"])
        self.check(True, "build-orchestrator", ["scraper/a.py", "docs/SOURCES.md", "AGENTS.md"])

    def test_other_agents_are_free(self) -> None:
        self.check(False, "general-purpose", ["a.py"])
        self.check(False, "", ["a.py"])

    def test_broken_input_blocks(self) -> None:
        self.assertTrue(blocked("guard_edits.py", "not json"))


class GuardMessagesTest(unittest.TestCase):
    def test_component_agent_writes_only_to_its_component(self) -> None:
        for to in ("scraper-builder-record", "build-orchestrator", "main"):
            with self.subTest(to):
                self.assertFalse(message_blocked("scraper-builder", to))
        for to in ("middleware-builder", "a1b2c3", ""):
            with self.subTest(to):
                self.assertTrue(message_blocked("scraper-builder", to))

    def test_other_agents_write_to_all(self) -> None:
        self.assertFalse(message_blocked("build-orchestrator", "middleware-builder"))
        self.assertFalse(message_blocked("", "middleware-builder"))

    def test_agent_name_shows_the_component(self) -> None:
        self.assertFalse(start_blocked("scraper-builder", "scraper-builder-abola"))
        self.assertTrue(start_blocked("scraper-builder", "middleware-builder"))

    def test_broken_input_blocks(self) -> None:
        self.assertTrue(blocked("guard_messages.py", "not json"))


if __name__ == "__main__":
    unittest.main()
