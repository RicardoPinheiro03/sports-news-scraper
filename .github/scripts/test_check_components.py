import unittest

from check_components import find_problems


class FindProblemsTest(unittest.TestCase):
    def test_allows_one_component_with_shared_files(self) -> None:
        files = ["scraper/a.py", "contracts/a.json", "docs/a.md", "ROADMAP.md"]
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


if __name__ == "__main__":
    unittest.main()
