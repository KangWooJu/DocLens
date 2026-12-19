"""Checks for the C3 copyrightYear and documentCopyTerms rules of tools/check_contracts.py on temporary legal copies.

The module imports jsonschema, so these tests are skipped without it (the contracts CI job runs them).
"""

import hashlib
import importlib.util
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

HAS_JSONSCHEMA = importlib.util.find_spec("jsonschema") is not None
if HAS_JSONSCHEMA:
    import check_contracts as contracts  # noqa: E402

COMMIT = "f2e4863de60e6a20e827a0aa3c524ffb3ae96ad4"
TERMS = b"Copies of this document may be made for your own use.\n"
UPSTREAM = b"= Spring Framework\n\n" + TERMS


def sha(body):
    return hashlib.sha256(body).hexdigest()


@unittest.skipUnless(HAS_JSONSCHEMA, "jsonschema is not installed")
class LegalCopyRulesTest(unittest.TestCase):

    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        patch = mock.patch.object(contracts, "LEGAL", self.root)
        patch.start()
        self.addCleanup(patch.stop)
        sleep = mock.patch.object(contracts.time, "sleep")
        sleep.start()
        self.addCleanup(sleep.stop)

    def copy(self, version="7.1.0", year="2026", terms=TERMS, declare=True, notice=b"Spring ${version} 2002-${copyright}\n"):
        directory = self.root / f"spring-framework-{version}"
        directory.mkdir()
        (directory / "LICENSE.txt").write_bytes(b"license\n")
        (directory / "NOTICE.txt").write_bytes(notice)
        source = {
            "project": "spring-framework",
            "exactVersion": version,
            "repository": "https://github.com/spring-projects/spring-framework",
            "tag": f"v{version}",
            "commit": COMMIT,
            "license": "Apache-2.0",
            "licenseFile": {"path": "LICENSE.txt", "sha256": sha(b"license\n")},
            "noticeTemplate": {"path": "notice.txt", "sha256": sha(notice)},
        }
        if year is not None:
            source["copyrightYear"] = year
        if declare:
            source["documentCopyTerms"] = {"path": "index.adoc", "sha256": sha(UPSTREAM)}
        if terms is not None:
            (directory / "COPY-TERMS.txt").write_bytes(terms)
        (directory / "source.json").write_text(json.dumps(source), encoding="utf-8")
        return directory.name

    def pinned(self):
        problems = []
        return contracts.load_pinned(problems), problems

    def upstream(self, name, bodies):
        def urlopen(url, timeout):
            body = bodies[url.rsplit("/", 1)[1]]
            if isinstance(body, OSError):
                raise body
            return io.BytesIO(body)

        pinned, problems = self.pinned()
        with mock.patch.object(contracts.urllib.request, "urlopen", urlopen):
            compared = contracts.check_upstream(pinned, [f"{contracts.LEGAL_DIR}{name}/source.json"], problems)
        return compared, problems

    def test_valid_copy_has_no_problems(self):
        self.copy()
        self.assertEqual([], self.pinned()[1])

    def test_copyright_placeholder_needs_a_four_digit_year(self):
        self.copy("1.0.0", year=None)
        self.copy("2.0.0", year="26")
        self.copy("3.0.0", year=None, notice=b"Spring ${version}\n")

        problems = self.pinned()[1]

        self.assertEqual(2, len(problems))
        self.assertIn("spring-framework-1.0.0/source.json: NOTICE.txt has ${copyright}", problems[0])
        self.assertIn("spring-framework-2.0.0/source.json: copyrightYear must be 4 digits", problems[1])

    def test_copy_terms_file_and_declaration_come_together(self):
        self.copy("1.0.0", terms=None)
        self.copy("2.0.0", declare=False)
        self.copy("3.0.0", terms=b" \n")

        problems = self.pinned()[1]

        self.assertEqual(
            [
                "spring-framework-1.0.0/COPY-TERMS.txt: missing or empty",
                "spring-framework-2.0.0/COPY-TERMS.txt: present but source.json has no documentCopyTerms",
                "spring-framework-3.0.0/COPY-TERMS.txt: missing or empty",
            ],
            problems,
        )

    def test_upstream_file_must_match_sha256_and_contain_the_terms(self):
        name = self.copy()
        good = {"LICENSE.txt": b"license\n", "notice.txt": b"Spring ${version} 2002-${copyright}\n"}

        compared, problems = self.upstream(name, {**good, "index.adoc": UPSTREAM})
        self.assertEqual([], problems)
        self.assertEqual(3, len(compared))

        _, problems = self.upstream(name, {**good, "index.adoc": UPSTREAM + b"x"})
        self.assertEqual(
            [
                f"{name}/COPY-TERMS.txt: upstream index.adoc sha256 differs from source.json",
            ],
            problems,
        )

        _, problems = self.upstream(name, {**good, "index.adoc": OSError("offline")})
        self.assertEqual(1, len(problems))
        self.assertIn(f"{name}/COPY-TERMS.txt: upstream fetch failed", problems[0])

    def test_terms_missing_from_upstream_are_reported(self):
        name = self.copy()
        upstream = b"= Spring Framework\n"
        source = json.loads((self.root / name / "source.json").read_text(encoding="utf-8"))
        source["documentCopyTerms"]["sha256"] = sha(upstream)
        (self.root / name / "source.json").write_text(json.dumps(source), encoding="utf-8")

        _, problems = self.upstream(
            name,
            {"LICENSE.txt": b"license\n", "notice.txt": b"Spring ${version} 2002-${copyright}\n", "index.adoc": upstream},
        )

        self.assertEqual([f"{name}/COPY-TERMS.txt: text is not in upstream index.adoc"], problems)


if __name__ == "__main__":
    unittest.main()
