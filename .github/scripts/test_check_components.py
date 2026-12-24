import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from check_components import find_problems

SCRIPT = Path(__file__).resolve().parent / "check_components.py"


class FindProblemsTest(unittest.TestCase):
    def test_allows_one_component_with_shared_files(self) -> None:
        files = ["scraper/a.py", "contracts/a.json", "docs/a.md", "features/a.md", "ROADMAP.md"]
        self.assertEqual(find_problems(files), [])

    def test_allows_a_workflow_for_the_component(self) -> None:
        self.assertEqual(find_problems(["scraper/a.py", ".github/workflows/checks.yml"]), [])

    def test_allows_changes_without_a_component(self) -> None:
        self.assertEqual(find_problems(["AGENTS.md", ".claude/settings.json"]), [])

    def test_refuses_two_components(self) -> None:
        problems = find_problems(["scraper/a.py", "middleware/a.go"])
        self.assertEqual(len(problems), 1)
        self.assertIn("middleware, scraper", problems[0])

    def test_refuses_a_component_together_with_the_barriers(self) -> None:
        for barrier in (".claude/hooks/a.py", ".github/workflows/components.yml"):
            with self.subTest(barrier):
                self.assertEqual(len(find_problems(["scraper/a.py", barrier])), 1)


class CommandTest(unittest.TestCase):
    """Run the whole script on a small Git repo."""

    def setUp(self) -> None:
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.repo = Path(folder.name)
        self.git("init", "-q")
        self.commit("scraper/a.py")
        self.base = self.git("rev-parse", "HEAD")

    def git(self, *args: str) -> str:
        identity = ["-c", "user.name=test", "-c", "user.email=test@example.com"]
        command = ["git", *identity, "-c", "commit.gpgsign=false", *args]
        result = subprocess.run(command, cwd=self.repo, check=True, capture_output=True, text=True)
        return result.stdout.strip()

    def commit(self, *files: str) -> None:
        for name in files:
            path = self.repo / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(name)
        self.git("add", "-A")
        self.git("commit", "-q", "-m", "test")

    def run_check(self, label: str = "false") -> int:
        command = [sys.executable, str(SCRIPT), self.base, "HEAD"]
        env = {**os.environ, "CROSS_COMPONENT": label}
        return subprocess.run(command, cwd=self.repo, env=env, capture_output=True).returncode

    def test_passes_for_one_component(self) -> None:
        self.commit("scraper/b.py", "docs/a.md")
        self.assertEqual(self.run_check(), 0)

    def test_fails_for_two_components_without_the_label(self) -> None:
        self.commit("scraper/b.py", "middleware/a.go")
        self.assertEqual(self.run_check(), 1)
        self.assertEqual(self.run_check(label="true"), 0)

    def test_a_moved_file_counts_in_both_folders(self) -> None:
        (self.repo / "middleware").mkdir()
        self.git("mv", "scraper/a.py", "middleware/a.py")
        self.git("commit", "-q", "-m", "test")
        self.assertEqual(self.run_check(), 1)


if __name__ == "__main__":
    unittest.main()
