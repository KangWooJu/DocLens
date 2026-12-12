import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "hooks"))

from cap_web_calls import normalized_url, tokens, url_allowed  # noqa: E402

HOOK = Path(__file__).resolve().parents[1] / "hooks" / "cap_web_calls.py"

PREFIXES = [
    "raw.githubusercontent.com/spring-projects/spring-boot/v3.5.16/",
    "github.com/spring-projects/spring-boot/blob/v3.5.16/",
    "raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/",
    "github.com/spring-projects/spring-boot/blob/v4.1.2/",
]

RAW = "https://raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/"


class UrlAllowlistTests(unittest.TestCase):
    def test_url_table(self):
        table = [
            (RAW + "module/x.adoc", True),
            ("https://RAW.GitHubUserContent.com/spring-projects/spring-boot/v4.1.2/x.adoc", True),
            ("https://github.com/spring-projects/spring-boot/blob/v3.5.16/a/b.java?plain=1#L3", True),
            # Path case stays: another tag
            ("https://raw.githubusercontent.com/spring-projects/spring-boot/V4.1.2/x.adoc", False),
            # Encoded separators and dot segments are resolved before the prefix check
            ("https://raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2%2F..%2F..%2Fother/x", False),
            (RAW + "../main/x.adoc", False),
            (RAW + "%2e%2e/main/x.adoc", False),
            (RAW + "%252e%252e/main/x.adoc", False),
            (RAW + "a/../b.adoc", True),
            # Prefix boundary: v4.1.20 is not below v4.1.2/
            ("https://raw.githubusercontent.com/spring-projects/spring-boot/v4.1.20/x", False),
            ("https://raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2", False),
            ("https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.0-Migration-Guide", False),
            ("https://docs.spring.io/spring-boot/4.1.2/reference/index.html", False),
            ("http://raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/x", False),
            ("https://raw.githubusercontent.com:8443/spring-projects/spring-boot/v4.1.2/x", False),
            ("https://user@raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/x", False),
            ("https://raw.githubusercontent.com/spring-projects/spring-boot/v4.0.9/x", False),
            (None, False),
        ]
        for url, allowed in table:
            with self.subTest(url=url):
                self.assertEqual(url_allowed(url, PREFIXES), allowed)

    def test_normalized_form(self):
        self.assertEqual(
            normalized_url("https://GitHub.com/spring-projects/spring-boot/blob/v4.1.2/a/./b/"),
            "github.com/spring-projects/spring-boot/blob/v4.1.2/a/b/",
        )

    def test_token_estimate_is_characters_over_four_rounded_up(self):
        self.assertEqual(tokens("x" * 9), 3)
        self.assertEqual(tokens([{"type": "text", "text": "x" * 8}]), 2)
        self.assertEqual(tokens({"content": [{"type": "text", "text": "x" * 4}]}), 1)


class ArmHookTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.env = {
            "DOCLENS_EVAL_CAP_DIR": self.dir,
            "DOCLENS_EVAL_MAX_SEARCHES": "0",
            "DOCLENS_EVAL_MAX_FETCHES": "2",
            "DOCLENS_EVAL_FETCH_PREFIXES": ",".join(PREFIXES),
            "DOCLENS_EVAL_MAX_DOCLENS_CALLS": "8",
            "DOCLENS_EVAL_MAX_DOCLENS_TOKENS": "32000",
        }

    def call(self, tool, tool_input=None, event_name="PreToolUse", response=None, env=None):
        event = {"session_id": "s-1", "hook_event_name": event_name, "tool_name": tool, "tool_input": tool_input or {}}
        if response is not None:
            event["tool_response"] = response
        completed = subprocess.run(
            [sys.executable, str(HOOK)],
            input=json.dumps(event),
            env=self.env if env is None else env,
            capture_output=True,
            text=True,
            check=True,
        )
        if not completed.stdout.strip():
            return "allow"
        return json.loads(completed.stdout)["hookSpecificOutput"]["permissionDecision"]

    def state(self):
        return json.loads((Path(self.dir) / "s-1.json").read_text())

    def test_ninth_capped_doclens_call_is_denied(self):
        decisions = [self.call("mcp__doclens__search_docs") for _ in range(9)]
        self.assertEqual(decisions, ["allow"] * 8 + ["deny"])
        # Not capped
        self.assertEqual(self.call("mcp__doclens__get_status"), "allow")
        self.assertEqual(self.call("mcp__doclens__list_versions"), "allow")
        self.assertEqual(self.state()["DocLens"], 8)

    def test_token_cap_denies_the_next_call(self):
        self.assertEqual(self.call("mcp__doclens__get_document_section"), "allow")
        self.call("mcp__doclens__get_document_section", event_name="PostToolUse", response="x" * 128000)
        self.assertEqual(self.state()["DocLensTokens"], 32000)
        self.assertEqual(self.call("mcp__doclens__search_docs"), "deny")

    def test_web_search_is_denied_and_fetch_needs_an_allowed_url(self):
        self.assertEqual(self.call("WebSearch", {"query": "q"}), "deny")
        self.assertEqual(self.call("WebFetch", {"url": RAW + "x.adoc"}), "allow")
        self.assertEqual(self.call("WebFetch", {"url": "https://docs.spring.io/spring-boot/4.1.2/x"}), "deny")
        self.assertEqual(self.call("WebFetch", {"url": RAW + "y.adoc"}), "allow")
        self.assertEqual(self.call("WebFetch", {"url": RAW + "z.adoc"}), "deny")
        state = self.state()
        self.assertEqual((state["WebFetch"], state["WebFetchUrlDenied"], state["WebFetchDenied"]), (2, 1, 1))
        self.assertEqual(state["deniedUrls"], ["https://docs.spring.io/spring-boot/4.1.2/x"])

    def test_doclens_caps_fail_closed(self):
        env = {key: value for key, value in self.env.items() if key != "DOCLENS_EVAL_MAX_DOCLENS_TOKENS"}
        self.assertEqual(self.call("mcp__doclens__search_docs", env=env), "deny")
        self.assertEqual(self.call("WebFetch", {"url": RAW + "x"}, env=self.env | {"DOCLENS_EVAL_FETCH_PREFIXES": ""}), "deny")


if __name__ == "__main__":
    unittest.main()
