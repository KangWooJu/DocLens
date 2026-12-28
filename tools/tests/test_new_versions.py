"""The weekly issue and pull request for new Spring versions. Offline: GitHub and the registration are replaced."""

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

import new_versions  # noqa: E402
import register_version as tool  # noqa: E402

BOT = {"login": "github-actions[bot]"}
PERSON = {"login": "someone"}

# Stands in for the gh CLI: logs each call and answers like GitHub
GH = """#!/bin/sh
printf '%s\\n' "$*" >> "$GH_LOG"
case "$1 $2" in
  "issue create") echo https://github.com/KangWooJu/DocLens/issues/400 ;;
  "pr create") exit "${PR_EXIT:-0}" ;;
esac
"""


def release(tag):
    return {"tag_name": tag, "draft": False, "prerelease": False}


class FindTests(unittest.TestCase):
    def find(self, boot, issues=(), pulls=(), wanted=None, add=None, today="2026-12-28"):
        """Run main against these releases; return ({file: text}, [(project, version) registered])."""
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "proposal"
            answers = {
                "repos/KangWooJu/DocLens/issues?state=all&per_page=100": issues,
                "repos/KangWooJu/DocLens/pulls?state=open&per_page=100": pulls,
            }
            added = mock.Mock(side_effect=add or (lambda root, project, version: f"### {project} {version}"))
            with (
                mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "KangWooJu/DocLens"}),
                mock.patch.object(new_versions, "pages", lambda path: answers[path]),
                mock.patch.object(new_versions, "datetime") as clock,
                mock.patch.multiple(
                    tool,
                    released=lambda: {"spring-boot": [release(tag) for tag in boot], "spring-framework": []},
                    registered=lambda root: {
                        "spring-boot": ["4.2.1", "4.1.4", "2.7.18"],
                        "spring-framework": ["7.1.1"],
                    },
                    add=added,
                ),
                mock.patch("builtins.print"),
            ):
                clock.date.today.return_value.isoformat.return_value = today
                new_versions.main(ROOT, output, wanted)
            files = {path.name: path.read_text(encoding="utf-8") for path in output.glob("*")}
            return files, [call.args[1:] for call in added.call_args_list]

    def test_nothing_new_writes_nothing(self):
        self.assertEqual(({}, []), self.find(["v4.2.1", "v3.4.9"]))

    def test_new_patches_share_one_issue_and_one_pull_request(self):
        files, added = self.find(["v4.2.2", "v4.1.5"])

        self.assertEqual([("spring-boot", "4.1.5"), ("spring-boot", "4.2.2")], added)
        self.assertEqual("feat: register Spring Boot 4.1.5 and Spring Boot 4.2.2\n", files["title.txt"])
        self.assertIn("- Refs #ISSUE\n", files["pr.md"])
        self.assertIn("### spring-boot 4.1.5\n\n### spring-boot 4.2.2\n", files["pr.md"])
        self.assertEqual(
            "<!-- new-version:spring-boot-4.2.2 -->\n<!-- new-version:spring-boot-4.1.5 -->\n", files["markers.txt"]
        )

    def test_a_version_named_by_an_earlier_issue_is_not_reported_again(self):
        issue = {"user": BOT, "body": "text\n<!-- new-version:spring-boot-4.2.2 -->\n"}

        self.assertEqual(({}, []), self.find(["v4.2.2"], issues=[issue, {"user": BOT, "body": None}]))

    def test_an_issue_of_another_person_does_not_hide_a_version(self):
        issue = {"user": PERSON, "body": "<!-- new-version:spring-boot-4.2.2 -->"}

        self.assertEqual([("spring-boot", "4.2.2")], self.find(["v4.2.2"], issues=[issue])[1])

    def test_an_open_pull_request_holds_new_patches_back_but_not_what_to_decide(self):
        pull = {"user": BOT, "head": {"ref": "400-feat-register-versions"}}

        self.assertEqual(({}, []), self.find(["v4.2.2"], pulls=[pull]))
        files, added = self.find(["v4.2.2", "v4.3.0"], pulls=[pull])
        self.assertEqual([], added)
        self.assertEqual("<!-- new-line:spring-boot-4.3 -->\n", files["markers.txt"])

    def test_only_a_pull_request_of_the_workflow_holds_new_patches_back(self):
        for user, branch in ((PERSON, "400-feat-register-versions"), (BOT, "400-feat-other")):
            with self.subTest(branch, user=user["login"]):
                pull = {"user": user, "head": {"ref": branch}}
                self.assertEqual([("spring-boot", "4.2.2")], self.find(["v4.2.2"], pulls=[pull])[1])

    def test_the_end_of_support_is_reported_once(self):
        files, _ = self.find([], today="2028-08-01")
        self.assertIn("Commercial support of Spring Boot 4.1 ended on 2028-07-31", files["issue.md"])
        self.assertEqual("<!-- support-ended:spring-boot-4.1 -->\n", files["markers.txt"])

        self.assertEqual(
            ({}, []), self.find([], issues=[{"user": BOT, "body": files["markers.txt"]}], today="2028-08-01")
        )

    def test_many_versions_are_counted_in_the_title(self):
        files, _ = self.find([f"v4.2.{patch}" for patch in range(2, 7)])

        self.assertEqual("feat: register 5 Spring versions\n", files["title.txt"])
        self.assertIn("Spring Boot 4.2.6", files["pr.md"])

    def test_new_lines_and_the_older_layout_give_an_issue_only(self):
        files, added = self.find(["v4.3.0", "v2.7.19"])

        self.assertEqual([], added)
        self.assertEqual(["issue.md", "markers.txt", "title.txt"], sorted(files))
        self.assertIn("Spring Boot 4.3 is a new line", files["issue.md"])
        self.assertIn("Spring Boot 2.7.19 has the older source layout", files["issue.md"])

    def test_a_version_that_cannot_be_registered_is_named_with_its_reason(self):
        def add(root, project, version):
            if version == "4.1.5":
                raise tool.Stop("no documentation folder")
            return f"### {version}"

        files, _ = self.find(["v4.2.2", "v4.1.5"], add=add)

        self.assertEqual("feat: register Spring Boot 4.2.2\n", files["title.txt"])
        self.assertIn("- Spring Boot 4.1.5: no documentation folder\n", files["issue.md"])
        self.assertIn("new-version:spring-boot-4.1.5", files["markers.txt"])
        self.assertNotIn("4.1.5", files["pr.md"])

    def test_no_answer_from_github_fails_the_run_instead_of_reporting_the_version(self):
        with self.assertRaises(tool.GitHubError):
            self.find(["v4.2.2"], add=mock.Mock(side_effect=tool.GitHubError("rate limit")))

    def test_a_given_version_skips_the_search_and_fails_when_it_cannot_be_registered(self):
        issue = {"user": BOT, "body": "<!-- new-version:spring-boot-3.5.13 -->"}

        files, added = self.find(["v4.2.2"], issues=[issue], wanted="spring-boot-3.5.13")
        self.assertEqual([("spring-boot", "3.5.13")], added)
        self.assertEqual("feat: register Spring Boot 3.5.13\n", files["title.txt"])

        with self.assertRaisesRegex(tool.Stop, "already registered"):
            self.find([], wanted="spring-boot-4.2.1", add=mock.Mock(side_effect=tool.Stop("already registered")))
        for wrong in ("3.5.13", "spring-boot-3.5", "spring-boot-3.5.13;id", "../spring-boot-3.5.13"):
            with self.subTest(wrong), self.assertRaises(tool.Stop):
                self.find([], wanted=wrong)


class OpenTests(unittest.TestCase):
    """tools/open_proposal.sh with a local remote and a stand-in for gh."""

    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.home = Path(temporary.name)
        self.repository, self.proposal, self.log = (self.home / name for name in ("repository", "proposal", "gh.log"))
        (self.home / "bin").mkdir()
        (self.home / "bin/gh").write_text(GH, encoding="utf-8")
        (self.home / "bin/gh").chmod(0o755)
        self.git(self.home, "init", "-q", "--bare", "remote.git")
        self.git(self.home, "init", "-q", "-b", "dev", "repository")
        (self.repository / "NOTICE").write_text("old\n", encoding="utf-8")
        self.git(self.repository, "add", ".")
        self.git(self.repository, "-c", "user.name=t", "-c", "user.email=t@localhost", "commit", "-q", "-m", "first")
        self.git(self.repository, "remote", "add", "origin", "../remote.git")

        (self.repository / "NOTICE").write_text("new\n", encoding="utf-8")
        self.proposal.mkdir()
        for name, text in {
            "title.txt": "feat: register Spring Boot 4.2.2\n",
            "issue.md": "issue text\n",
            "markers.txt": "<!-- new-version:spring-boot-4.2.2 -->\n",
            "pr.md": "- Refs #ISSUE\n",
            "changes.patch": self.git(self.repository, "diff"),
        }.items():
            (self.proposal / name).write_text(text, encoding="utf-8")
        self.git(self.repository, "checkout", "-q", "NOTICE")

    def git(self, directory, *args):
        return subprocess.run(["git", *args], cwd=directory, check=True, capture_output=True, text=True).stdout

    def open(self, **environment):
        return subprocess.run(
            ["sh", str(ROOT / "tools/open_proposal.sh"), str(self.proposal)],
            cwd=self.repository,
            env={
                **os.environ,
                "PATH": f"{self.home / 'bin'}:{os.environ['PATH']}",
                "GH_LOG": str(self.log),
                **environment,
            },
            capture_output=True,
            text=True,
        )

    def test_opens_the_issue_the_branch_and_the_pull_request(self):
        result = self.open()

        self.assertEqual(0, result.returncode, result.stderr)
        branch = "400-feat-register-versions"
        self.assertEqual("new\n", self.git(self.home / "remote.git", "show", f"{branch}:NOTICE"))
        self.assertEqual(
            "feat: register Spring Boot 4.2.2\n\n",
            self.git(self.home / "remote.git", "log", "-1", "--format=%B", branch),
        )
        calls = self.log.read_text(encoding="utf-8")
        self.assertIn(f"pr create --base dev --head {branch} --title #400 feat: register Spring Boot 4.2.2", calls)
        self.assertIn("/pr-final.md --assignee KangWooJu --label feature\nissue edit 400 --body-file", calls)
        self.assertTrue(calls.endswith("/issue-final.md\n"))
        self.assertEqual("- Refs #400\n", (self.proposal / "pr-final.md").read_text(encoding="utf-8"))

    def test_an_issue_alone_opens_no_pull_request(self):
        (self.proposal / "pr.md").unlink()

        self.assertEqual(0, self.open().returncode)
        self.assertNotIn("issue close", self.log.read_text(encoding="utf-8"))
        self.assertEqual("", self.git(self.home / "remote.git", "branch"))
        self.assertNotIn("pr create", self.log.read_text(encoding="utf-8"))
        self.assertEqual(
            "issue text\n<!-- new-version:spring-boot-4.2.2 -->\n",
            (self.proposal / "issue-final.md").read_text(encoding="utf-8"),
        )

    def test_without_a_pull_request_the_issue_is_closed_and_gets_no_marker(self):
        self.assertNotEqual(0, self.open(PR_EXIT="1").returncode)
        calls = self.log.read_text(encoding="utf-8")
        self.assertNotIn("issue edit", calls)
        self.assertIn("issue close 400 --reason not planned", calls)


if __name__ == "__main__":
    unittest.main()
