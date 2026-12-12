import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from validity import classify, invalid_share  # noqa: E402

PREFIXES = ["raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/"]
FREEZE = {"model": "claude-sonnet-5-5", "claude_version": "2.1.400 (Claude Code)"}


def record(**change):
    value = {
        "status": "success",
        "init": {"model": "claude-sonnet-5-5", "mcp_servers": {"doclens": "connected"}},
        "configuration": {
            "mcp": {"mcpServers": {"doclens": {}}},
            "fetch_prefixes": PREFIXES,
            "claude_version": "2.1.400 (Claude Code)",
            "disable_autoupdater": "1",
        },
        "tool_calls": [],
        "fallbacks": {},
    }
    return value | change


def call(name, is_error=False, error_text=None, url=None):
    return {"name": name, "is_error": is_error, "error_text": error_text, "url": url}


class ClassifyTests(unittest.TestCase):
    def test_clean_run_is_valid(self):
        self.assertEqual(classify(record(), FREEZE)["reasons"], [])

    def test_infrastructure_errors_make_the_run_invalid(self):
        cases = [
            (record(status="instrumentation_error"), "instrumentation_error"),
            (record(status="error", error_text="API Error: 529 overloaded"), "api_error"),
            (record(status="error", error_text="API Error: 429 rate limited"), "api_error"),
            (record(status="error", error_text="something else"), "cli_error"),
            (record(init={"model": "claude-sonnet-5-5", "mcp_servers": {"doclens": "failed"}}), "mcp_not_connected"),
            (record(tool_calls=[call("mcp__doclens__search_docs", True, "MCP error -32000: Connection closed")]), "mcp_closed"),
            (record(fallbacks={"MODEL_UNAVAILABLE": 1}), "fallback"),
            (record(tool_calls=[call("WebFetch", url="https://docs.spring.io/spring-boot/4.1.2/x")]), "off_allowlist_fetch"),
            (record(init={"model": "claude-opus-5-5", "mcp_servers": {"doclens": "connected"}}), "model_mismatch"),
        ]
        for value, reason in cases:
            with self.subTest(reason=reason):
                result = classify(value, FREEZE)
                self.assertFalse(result["valid"])
                self.assertIn(reason, result["reasons"])
        changed = record()
        changed["configuration"] = changed["configuration"] | {"claude_version": "2.1.401", "disable_autoupdater": None}
        self.assertEqual(classify(changed, FREEZE)["reasons"], ["autoupdater_on", "cli_mismatch"])

    def test_agent_caused_errors_stay_valid_and_are_counted(self):
        calls = [
            call("mcp__doclens__search_docs", True, '{"error":{"code":"INVALID_INPUT"}}'),
            call("mcp__doclens__search_docs", True, "Call cap reached: DocLens 8/8 calls, 900/32000 tokens"),
            call("WebFetch", True, "WebFetch URL outside the allowlist for this run: https://docs.spring.io/x"),
            call("WebFetch", True, "Request failed with status code 404", url=PREFIXES[0]),
        ]
        result = classify(record(status="timeout", tool_calls=calls), FREEZE)
        self.assertTrue(result["valid"])
        self.assertEqual(
            result["agent"],
            {"tool_errors": 2, "hook_denials": 2, "web_fetch_errors": 1, "timeout": True},
        )

    def test_invalid_share(self):
        self.assertEqual(invalid_share([{"valid": True}, {"valid": False}]), 0.5)
        self.assertIsNone(invalid_share([]))


if __name__ == "__main__":
    unittest.main()
