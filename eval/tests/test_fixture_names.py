"""Allowlist check (design §4.3): property names in graph fixtures and Phase 6 synthetic test data must be listed in
graph-fixture-names.txt, which holds only names already public in the tuning set and the research notes."""

import re
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from relations import covers  # noqa: E402

REPO = Path(__file__).resolve().parents[2]
ALLOWLIST = REPO / "graph-fixture-names.txt"

# Files and directories under the check; later PRs add their fixtures, golden tests, rule files and example TSVs
CHECKED = [
    "eval/tests/test_relations.py",
    "eval/tests/test_judge_phase6.py",
    "eval/tests/test_arm_hooks.py",
    "eval/tests/test_gate_arms.py",
    "eval/tests/test_validity.py",
    "eval/tests/test_gate.py",
    "eval/tests/test_sealed_runs.py",
    "eval/tests/test_check_arm.py",
    "pipeline/src/test/resources/graph",
]

PROPERTY = re.compile(r"(?<![\w.-])(?:spring|management|server|logging)\.[a-z0-9]+(?:[.-][a-z0-9]+)*(?:\.\*)?")


def allowed_names(path=ALLOWLIST):
    lines = path.read_text(encoding="utf-8").splitlines()
    return {line.strip() for line in lines if line.strip() and not line.startswith("#")}


def unlisted(text, allowed):
    found = set(PROPERTY.findall(text))
    return sorted(name for name in found if not any(covers(entry, name) for entry in allowed))


def checked_files():
    for entry in CHECKED:
        path = REPO / entry
        if path.is_dir():
            yield from (child for child in sorted(path.rglob("*")) if child.is_file())
        elif path.is_file():
            yield path


class FixtureNameTests(unittest.TestCase):
    def test_checked_files_use_allowlisted_names_only(self):
        allowed = allowed_names()
        problems = {}
        for path in checked_files():
            names = unlisted(path.read_text(encoding="utf-8", errors="replace"), allowed)
            if names:
                problems[str(path.relative_to(REPO))] = names
        self.assertEqual(problems, {}, "names missing from graph-fixture-names.txt")

    def test_scanner_finds_property_names_and_honours_prefix_entries(self):
        allowed = {"spring.mongodb.*", "logging.file.name"}
        text = 'x = "spring.mongodb.uri"; y = `logging.file.name`; z = management.synthetic.not-listed'
        self.assertEqual(unlisted(text, allowed), ["management.synthetic.not-listed"])
        self.assertEqual(unlisted("org.springframework.boot spring-boot-starter", allowed), [])


if __name__ == "__main__":
    unittest.main()
