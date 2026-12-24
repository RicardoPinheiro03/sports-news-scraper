"""Fail when one pull request changes more than one component.

Every top-level folder is a component, except the shared ones below. So a new
app folder is protected without a change in this file.

Usage: check_components.py BASE HEAD. The environment variable CROSS_COMPONENT
is "true" when the owner allowed the pull request with the label.
"""

import os
import subprocess
import sys
from collections.abc import Iterable

LABEL = "cross-component"
SHARED = {".claude", ".github", "contracts", "docs", "features"}
# A pull request that builds an app must not loosen its own barriers.
BARRIERS = (
    ".claude/",
    ".github/scripts/check_components",
    ".github/scripts/test_check_components",
    ".github/workflows/components.yml",
)


def find_problems(files: Iterable[str]) -> list[str]:
    """Return one message for each broken rule."""
    files = list(files)
    components = sorted({f.split("/")[0] for f in files if "/" in f} - SHARED)
    barriers = sorted(f for f in files if f.startswith(BARRIERS))
    problems = []
    if len(components) > 1:
        problems.append(
            f"This pull request changes {len(components)} components: {', '.join(components)}. "
            "Use one pull request for each component."
        )
    if components and barriers:
        problems.append(
            "This pull request changes an app and also the agent rules or this check: "
            f"{', '.join(barriers)}. Use a separate pull request for these files."
        )
    return problems


def changed_files(base: str, head: str) -> list[str]:
    """List the changed files. A moved file counts in its old and its new folder."""
    output = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", "-z", f"{base}...{head}"],
        check=True,
        capture_output=True,
        text=True,
    ).stdout
    return [name for name in output.split("\0") if name]


def main() -> int:
    problems = find_problems(changed_files(sys.argv[1], sys.argv[2]))
    if not problems:
        print("OK: this pull request changes at most one component.")
        return 0
    print("\n".join(problems))
    if os.environ.get("CROSS_COMPONENT") == "true":
        print(f"Allowed, because the pull request has the label {LABEL}.")
        return 0
    print(f"If this is on purpose, the owner can add the label {LABEL}.")
    return 1


if __name__ == "__main__":
    sys.exit(main())
