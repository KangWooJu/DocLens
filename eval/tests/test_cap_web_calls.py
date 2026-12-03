import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HOOK = Path(__file__).resolve().parents[1] / "hooks" / "cap_web_calls.py"


class CapWebCallsTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.env = {"DOCLENS_EVAL_CAP_DIR": self.dir, "DOCLENS_EVAL_MAX_SEARCHES": "2", "DOCLENS_EVAL_MAX_FETCHES": "1"}

    def call(self, tool, session="s-1", env=None, stdin=None):
        event = {"session_id": session, "hook_event_name": "PreToolUse", "tool_name": tool, "tool_input": {}}
        completed = subprocess.run(
            [sys.executable, str(HOOK)],
            input=stdin if stdin is not None else json.dumps(event),
            env=self.env if env is None else env,
            capture_output=True,
            text=True,
            check=True,
        )
        if not completed.stdout.strip():
            return "allow"
        output = json.loads(completed.stdout)["hookSpecificOutput"]
        self.assertEqual(output["hookEventName"], "PreToolUse")
        return output["permissionDecision"], output["permissionDecisionReason"]

    def test_denies_past_the_cap_with_separate_counts_per_tool(self):
        self.assertEqual(self.call("WebSearch"), "allow")
        self.assertEqual(self.call("WebFetch"), "allow")
        self.assertEqual(self.call("WebSearch"), "allow")
        self.assertEqual(self.call("WebSearch"), ("deny", "Call cap reached: WebSearch 2/2 for this run"))
        self.assertEqual(self.call("WebFetch"), ("deny", "Call cap reached: WebFetch 1/1 for this run"))

    def test_counts_per_session(self):
        self.assertEqual(self.call("WebFetch", session="a"), "allow")
        self.assertEqual(self.call("WebFetch", session="b"), "allow")
        self.assertEqual(self.call("WebFetch", session="a")[0], "deny")

    def test_other_tools_pass_untouched(self):
        self.assertEqual(self.call("Read"), "allow")

    def test_fails_closed(self):
        self.assertEqual(self.call("WebSearch", env={"DOCLENS_EVAL_CAP_DIR": self.dir})[0], "deny")
        self.assertEqual(self.call("WebSearch", stdin="not json")[0], "deny")


if __name__ == "__main__":
    unittest.main()
