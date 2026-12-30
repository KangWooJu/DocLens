"""Finding and registering a new Spring version. Offline: rules, file formats and NOTICE against the committed files."""

import hashlib
import json
import re
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

import register_version as tool  # noqa: E402

VERSIONS = {
    "spring-boot": ["4.2.1", "4.2.0", "4.1.4", "3.5.16", "3.5.14", "2.7.18"],
    "spring-framework": ["7.1.1", "6.2.19", "5.3.39"],
}


def release(tag, draft=False, prerelease=False):
    return {"tag_name": tag, "draft": draft, "prerelease": prerelease}


def classify(boot=(), framework=(), today="2026-12-28"):
    releases = {
        "spring-boot": [item if isinstance(item, dict) else release(item) for item in boot],
        "spring-framework": [item if isinstance(item, dict) else release(item) for item in framework],
    }
    return tool.classify(releases, VERSIONS, today)


class CheckTests(unittest.TestCase):
    def test_newer_patches_of_registered_lines_newest_first(self):
        found = classify(["v4.1.5", "v4.2.10", "v4.2.2", "v4.2.1"], ["v7.1.2"])

        self.assertEqual(
            [
                {"project": "spring-framework", "version": "7.1.2"},
                {"project": "spring-boot", "version": "4.2.10"},
                {"project": "spring-boot", "version": "4.2.2"},
                {"project": "spring-boot", "version": "4.1.5"},
            ],
            found["register"],
        )

    def test_missing_old_patches_and_old_lines_are_ignored(self):
        found = classify(["v4.1.3", "v3.5.15", "v3.4.13", "v3.0.0", "v2.6.15"], ["v6.1.21", "v5.2.25.RELEASE"])

        self.assertEqual([[], [], [], []], list(found.values()))

    def test_drafts_and_prereleases_are_ignored(self):
        found = classify(
            [release("v4.2.2", draft=True), release("v4.2.2", prerelease=True), "v4.3.0-M1", "v4.3.0-RC1"]
        )

        self.assertEqual([[], [], [], []], list(found.values()))

    def test_only_a_line_above_all_registered_lines_is_new(self):
        found = classify(["v4.3.1", "v4.3.0", "v4.10.0"], ["v6.3.0"])

        self.assertEqual([], found["register"])
        self.assertEqual(
            [
                {"project": "spring-boot", "line": "4.10", "version": "4.10.0"},
                {"project": "spring-boot", "line": "4.3", "version": "4.3.1"},
            ],
            found["newLines"],
        )

    def test_new_tags_of_the_older_layout_are_not_registered(self):
        found = classify(["v2.7.19"], ["v5.3.40"])

        self.assertEqual([], found["register"])
        self.assertEqual(["5.3.40", "2.7.19"], [item["version"] for item in found["withoutRule"]])

    def test_support_ends_after_the_last_day(self):
        def ended(today):
            return sorted(f"{item['project']} {item['line']}" for item in classify(today=today)["supportEnded"])

        self.assertEqual(["spring-boot 4.1"], ended("2028-12-31"))
        self.assertEqual(["spring-boot 4.1", "spring-boot 4.2", "spring-framework 7.1"], ended("2029-01-01"))

    def test_every_registered_line_has_a_support_date(self):
        for project, versions in tool.registered(ROOT).items():
            self.assertTrue(versions)
            for version in versions:
                with self.subTest(project=project, version=version):
                    self.assertRegex(tool.SUPPORT_ENDS[project, tool.line(version)], r"\A\d{4}-\d\d-\d\d\Z")


def without(notice, source, body):
    """NOTICE without one version: its header line, and its text when no other version shares it."""
    header = tool.notice_header(source)
    alone = re.search(rf"(?m)(?<!:\n)^{re.escape(header)}\n{re.escape(body)}\n", notice)
    return notice.replace(alone.group() if alone else header, "", 1)


class NoticeTests(unittest.TestCase):
    notice = (ROOT / "NOTICE").read_text(encoding="utf-8")
    sources = tool.pinned(ROOT)

    def template(self, name):
        return (ROOT / tool.LEGAL / name / "NOTICE.txt").read_text(encoding="utf-8")

    def fixed(self, name, version, template):
        """source.json and NOTICE text of a version that does not exist yet."""
        digest = hashlib.sha256(template.encode()).hexdigest()
        pinned = {**self.sources[name], "exactVersion": version, "tag": f"v{version}"}
        return {**pinned, "noticeTemplate": {"path": "NOTICE", "sha256": digest}}, template

    def test_adding_a_registered_version_again_gives_the_committed_file(self):
        for name, source in self.sources.items():
            # Registered by hand with an extra paragraph of its own
            if (source["project"], tool.line(source["exactVersion"])) in tool.NO_RULE:
                continue
            with self.subTest(version=name):
                template = self.template(name)
                removed = without(self.notice, source, tool.notice_body(source, template))

                self.assertNotIn(tool.notice_header(source), removed)
                self.assertEqual(self.notice, tool.add_notice(removed, source, template, self.sources))

    def test_a_changed_fixed_notice_gets_its_own_text(self):
        old = self.template("spring-boot-4.2.1")
        shorter = old.rstrip("\n").rsplit("\n\n", 1)[0] + "\n"

        for text in (old + "One more component\n", shorter):
            source, template = self.fixed("spring-boot-4.2.1", "4.2.2", text)
            with self.subTest(length=len(text)):
                notice = tool.add_notice(self.notice, source, template, self.sources)

                self.assertIn(tool.notice_header(source) + "\n" + template + "\nSpring Boot 4.2.1 (tag", notice)
                self.assertEqual(self.notice, without(notice, source, template))

    def test_three_changed_fixed_notices_added_newest_first_stay_in_that_order(self):
        notice, known = self.notice, dict(self.sources)

        for version in ("4.2.2", "4.1.5", "4.0.12"):
            source, template = self.fixed("spring-boot-4.2.1", version, f"Text of the {version[:3]} line\n")
            notice = tool.add_notice(notice, source, template, known)
            known[f"spring-boot-{version}"] = source

        order = re.findall(r"(?m)^Spring Boot (\S+) \(tag", notice)
        self.assertEqual(["4.2.2", "4.1.5", "4.0.12", "4.2.1", "4.1.4", "4.0.11"], order[order.index("4.2.2") :])

    def test_every_framework_version_pins_its_copy_terms(self):
        for name, source in self.sources.items():
            if source["project"] == "spring-framework":
                self.assertIn("documentCopyTerms", source, name)

    def test_changed_copy_terms_a_second_copy_and_an_unknown_placeholder_stop(self):
        source = self.sources["spring-framework-7.1.1"]
        new = {**source, "exactVersion": "7.1.2", "tag": "v7.1.2"}
        template = self.template("spring-framework-7.1.1")

        for case in (
            lambda: tool.add_notice(self.notice, source, template, self.sources),
            lambda: tool.add_notice(self.notice, new, template, self.sources, "Copies of this document cost money.\n"),
            lambda: tool.add_notice(self.notice, new, template + "${unknown}\n", self.sources),
        ):
            with self.assertRaises(tool.Stop):
                case()


class FakeUpstream:
    """A small Framework source tree."""

    project, commit = "spring-framework", "a" * 40

    def __init__(self, version="7.1.2", **files):
        self.version = version
        legal = ROOT / tool.LEGAL / "spring-framework-7.1.1"
        self.files = {
            "gradle.properties": f"version={version}\n".encode(),
            "LICENSE.txt": (legal / "LICENSE.txt").read_bytes(),
            "NOTICE": (legal / "NOTICE.txt").read_bytes(),
            tool.FRAMEWORK_INDEX: b"= Title\n\n" + (legal / "COPY-TERMS.txt").read_bytes() + b"\nMore\n",
            "framework-docs/modules/ROOT/pages/languages.adoc": b"held",
            "framework-docs/modules/ROOT/partials/part.adoc": b"part",
            "framework-docs/src/main/java/Example.java": b"class Example {}",
            "spring-core/src/main/java/Other.java": b"class Other {}",
            **files,
        }
        self.files = {path: data for path, data in self.files.items() if data is not None}
        self.blobs = dict.fromkeys(self.files, "")

    def read(self, path):
        return self.files[path]


class AddTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        for path in (
            "NOTICE",
            "plugin/NOTICE",
            "collector/registry/spring-framework-7.1.1.json",
            "pipeline/src/main/resources/legal/spring-framework-7.1.1/source.json",
        ):
            (self.root / path).parent.mkdir(parents=True, exist_ok=True)
            (self.root / path).write_bytes((ROOT / path).read_bytes())

    def add(self, upstream):
        with mock.patch.object(tool, "Upstream", lambda project, version: upstream):
            return tool.add(self.root, upstream.project, upstream.version)

    def content(self):
        return {path: path.read_bytes() for path in self.root.rglob("*") if path.is_file()}

    def test_writes_the_registry_file_the_pinned_copies_and_both_notices(self):
        report = self.add(FakeUpstream())

        text = (self.root / "collector/registry/spring-framework-7.1.2.json").read_text(encoding="utf-8")
        pages, includes = json.loads(text)["sources"]
        root = "/spring-projects/spring-framework/" + "a" * 40 + "/"
        self.assertEqual([root + "gradle.properties", root + tool.FRAMEWORK_INDEX], pages["allowedPathPrefixes"])
        self.assertEqual(
            [
                root + "gradle.properties",
                root + "framework-docs/modules/ROOT/partials/part.adoc",
                root + "framework-docs/src/main/java/Example.java",
            ],
            includes["allowedPathPrefixes"],
        )
        copies = self.root / "pipeline/src/main/resources/legal/spring-framework-7.1.2"
        self.assertEqual(
            ["COPY-TERMS.txt", "LICENSE.txt", "NOTICE.txt", "source.json"],
            sorted(path.name for path in copies.iterdir()),
        )
        notice = (self.root / "NOTICE").read_text(encoding="utf-8")
        self.assertIn(f"Spring Framework 7.1.2 (tag v7.1.2, commit {'a' * 40}):\nSpring Framework 7.1.1 (", notice)
        self.assertEqual(notice, (self.root / "plugin/NOTICE").read_text(encoding="utf-8"))
        self.assertIn("1 pages, 2 includes", report)
        self.assertIn("NOTICE file: same as 7.1.1", report)

    def test_an_unexpected_source_stops_before_anything_is_written(self):
        before = self.content()
        page = "framework-docs/modules/ROOT/pages/"
        cases = {
            "registered": FakeUpstream("7.1.1"),
            "new line": FakeUpstream("7.2.0"),
            "older layout": FakeUpstream("5.3.40"),
            "other version": FakeUpstream(**{"gradle.properties": b"version=7.1.3\n"}),
            "other license": FakeUpstream(**{"LICENSE.txt": b"Other License\n"}),
            "no notice": FakeUpstream(NOTICE=None),
            "no copy terms": FakeUpstream(**{tool.FRAMEWORK_INDEX: b"= Title\n"}),
            "other copy terms": FakeUpstream(**{tool.FRAMEWORK_INDEX: b"Copies of this document cost money.\n"}),
            "path outside": FakeUpstream(**{page + "../../../x.adoc": b""}),
            "odd path": FakeUpstream(**{page + "a b.adoc": b""}),
        }

        for name, upstream in cases.items():
            with self.subTest(name), self.assertRaises(tool.Stop):
                self.add(upstream)
            self.assertEqual(before, self.content(), name)

    def test_a_missing_file_stops_and_an_error_of_github_does_not_count_as_one(self):
        answers = [{"sha": "a" * 40}, {"truncated": False, "tree": [{"path": "NOTICE", "type": "blob", "sha": "b"}]}]
        with mock.patch.object(tool, "gh", side_effect=answers):
            upstream = tool.Upstream("spring-boot", "4.2.2")

        with self.assertRaises(tool.Stop):
            upstream.read("gradle.properties")
        failed = mock.Mock(returncode=1, stderr="HTTP 502")
        with mock.patch.object(tool.subprocess, "run", return_value=failed), self.assertRaises(tool.GitHubError):
            upstream.read("NOTICE")

    def test_committed_registry_files_have_the_format_the_tool_writes(self):
        for path in sorted((ROOT / tool.REGISTRY).glob("*.json")):
            with self.subTest(path.name):
                text = path.read_text(encoding="utf-8")
                self.assertEqual(text, tool.render(json.loads(text)) + "\n")

    def test_boot_includes_are_the_partials_and_examples_the_pages_read(self):
        docs = "documentation/spring-boot-docs/"
        modules = docs + "src/docs/antora/modules/"
        upstream = mock.Mock(project="spring-boot")
        upstream.blobs = dict.fromkeys(
            [
                modules + "reference/pages/a.adoc",
                modules + "reference/partials/nav.adoc",
                modules + "reference/partials/unread.adoc",
                modules + "how-to/examples/code.txt",
                modules + "how-to/pages/b.adoc",
                docs + "src/main/java/A.java",
            ],
            "",
        )
        upstream.texts.return_value = [
            "include::partial$nav.adoc[]\ninclude::how-to:example$code.txt[tag=x]\ninclude::partial$missing.adoc[]\n"
        ]

        self.assertEqual(
            (
                [modules + "reference/pages/a.adoc"],
                [
                    docs + "src/main/java/A.java",
                    modules + "how-to/examples/code.txt",
                    modules + "reference/partials/nav.adoc",
                ],
            ),
            tool.sources(upstream),
        )


if __name__ == "__main__":
    unittest.main()
