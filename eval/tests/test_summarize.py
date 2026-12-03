import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from run_case import CASES  # noqa: E402
from summarize import summarize  # noqa: E402

FIXTURE = Path(__file__).parent / "fixtures" / "case2-stream.jsonl"


class SummarizeTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dir)
        self.stream = self.dir / "stream.jsonl"
        shutil.copy(FIXTURE, self.stream)

    def test_totals_include_the_subagent_model_and_main_loop_stays_separate(self):
        record = summarize(self.stream, CASES["2"])

        self.assertEqual(record["status"], "success")
        self.assertEqual(record["num_turns"], 5)
        self.assertEqual(record["total_cost_usd_estimate"], 0.12)
        self.assertEqual(set(record["model_usage"]), {"claude-sonnet-5-5", "claude-haiku-4-5"})
        self.assertEqual(record["model_usage_total"]["input_tokens"], 5010)
        self.assertEqual(record["model_usage_total"]["cache_read_input_tokens"], 40000)
        self.assertEqual(record["main_loop_usage"]["input_tokens"], 10)
        self.assertEqual(record["main_loop_usage"]["web_search_requests"], 1)

    def test_tool_calls_count_subagent_calls_sizes_and_denials(self):
        record = summarize(self.stream, CASES["2"])

        self.assertEqual(record["web"], {"search_calls": 1, "fetch_calls": 2, "search_errors": 0, "fetch_errors": 1})
        by_id = {call["id"]: call for call in record["tool_calls"]}
        self.assertEqual(by_id["t3"]["parent_tool_use_id"], "t2")
        self.assertEqual(by_id["t3"]["result_chars"], len("server.port defaults to 8080"))
        self.assertTrue(by_id["t4"]["is_error"])
        self.assertEqual([call["id"] for call in record["tool_failures"]], ["t4"])
        self.assertEqual(record["permission_denials"][0]["tool_name"], "WebFetch")

    def rewrite_init(self, change):
        events = [json.loads(line) for line in self.stream.read_text().splitlines()]
        change(events[0])
        self.stream.write_text("".join(json.dumps(event) + "\n" for event in events))

    def test_builtin_plugins_and_bundled_skills_are_clean(self):
        record = summarize(self.stream, CASES["2"])

        self.assertEqual(record["init"]["contamination"], [])
        self.assertEqual(record["init"]["baseline"], "init-2.1.335.json")
        self.assertTrue(Path(record["answer_path"]).read_text().startswith("Set `server.port`."))

    def test_missing_webfetch_tool_is_recorded_but_not_contamination(self):
        self.rewrite_init(lambda init: init["tools"].remove("WebFetch"))

        init = summarize(self.stream, CASES["2"])["init"]

        self.assertEqual(init["missing_tools"], ["WebFetch"])
        self.assertEqual(init["contamination"], [])

    def test_unexpected_init_items_are_flagged(self):
        def contaminate(init):
            init["tools"].append("Bash")
            init["plugins"].append({"name": "caveman", "path": "/x", "source": "caveman@caveman"})
            init["skills"].append("spring-research")
            init["slash_commands"].append("caveman:caveman")
            init["mcp_servers"] = [{"name": "doclens", "status": "connected"}]

        self.rewrite_init(contaminate)

        flags = summarize(self.stream, CASES["2"])["init"]["contamination"]

        self.assertEqual(
            sorted(flags),
            [
                "unexpected MCP server doclens",
                "unexpected plugin caveman@caveman",
                "unexpected skill spring-research",
                "unexpected slash command caveman:caveman",
                "unexpected tool Bash",
            ],
        )

    def test_unknown_version_has_no_baseline(self):
        self.rewrite_init(lambda init: init.update(claude_code_version="0.0.0"))

        record = summarize(self.stream, CASES["2"])

        self.assertIsNone(record["init"]["baseline"])
        self.assertIn("init.baseline", record["null_reasons"])

    def test_missing_values_are_null_with_a_reason(self):
        lines = self.stream.read_text().splitlines()
        result = json.loads(lines[-1])
        del result["modelUsage"]["claude-haiku-4-5"]["cacheReadInputTokens"]
        del result["usage"]["server_tool_use"]
        self.stream.write_text("\n".join(lines[:-1] + [json.dumps(result)]) + "\n")

        record = summarize(self.stream, CASES["2"])

        self.assertIsNone(record["model_usage_total"]["cache_read_input_tokens"])
        self.assertIn("model_usage_total.cache_read_input_tokens", record["null_reasons"])
        self.assertIsNone(record["main_loop_usage"]["web_search_requests"])
        self.assertIn("main_loop_usage.web_search_requests", record["null_reasons"])

    def test_stream_without_result_is_an_instrumentation_error(self):
        self.stream.write_text(self.stream.read_text().splitlines()[0] + "\n")

        record = summarize(self.stream, CASES["2"])

        self.assertEqual(record["status"], "instrumentation_error")
        self.assertIsNone(record["total_cost_usd_estimate"])
        self.assertEqual(record["null_reasons"]["total_cost_usd_estimate"], "no result event")
        self.assertIsNone(record["answer_path"])


if __name__ == "__main__":
    unittest.main()
