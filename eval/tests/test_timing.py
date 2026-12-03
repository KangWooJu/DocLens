import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import run_case  # noqa: E402
from summarize import summarize, union_ms  # noqa: E402

SONNET = "claude-sonnet-5-5"


def assistant(message_id, usage, block):
    message = {"id": message_id, "usage": usage, "content": [block]}
    return {"type": "assistant", "parent_tool_use_id": None, "message": message}


def tool_use(call_id, name):
    return {"type": "tool_use", "id": call_id, "name": name, "input": {}}


def tool_result(call_id, content):
    block = {"type": "tool_result", "tool_use_id": call_id, "content": content}
    return {"type": "user", "message": {"content": [block]}}


def usage(fresh, creation, read):
    return {"input_tokens": fresh, "cache_creation_input_tokens": creation, "cache_read_input_tokens": read}


def model_usage(fresh, creation, read):
    return {
        "inputTokens": fresh,
        "outputTokens": 1,
        "cacheCreationInputTokens": creation,
        "cacheReadInputTokens": read,
        "webSearchRequests": 0,
        "costUSD": 0.01,
    }


# Case 3 shaped run: get_status while the server checks, then a search in parallel with a second get_status
EVENTS = [
    {"type": "system", "subtype": "init", "model": SONNET},
    assistant("a1", usage(10, 1000, 0), tool_use("g1", "mcp__doclens__get_status")),
    tool_result("g1", '{"readiness": "CHECKING"}'),
    assistant("a2", usage(5, 100, 1000), tool_use("s1", "mcp__doclens__search_docs")),
    assistant("a2", usage(5, 100, 1000), tool_use("g2", "mcp__doclens__get_status")),
    tool_result("g2", [{"type": "text", "text": '{"readiness": "READY"}'}]),
    tool_result("s1", '{"results": []}'),
    assistant("a3", usage(5, 50, 1100), {"type": "text", "text": "Answer"}),
    {
        "type": "result",
        "subtype": "success",
        "is_error": False,
        "result": "Answer",
        "usage": {**usage(20, 1150, 2100), "output_tokens": 30},
        "modelUsage": {SONNET: model_usage(20, 1150, 2100), "claude-haiku-5-5": model_usage(300, 0, 0)},
    },
]
TIMES = [500, 2000, 2600, 4000, 4100, 4300, 5000, 9000, 9100]


class TimingTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dir)
        self.stream = self.dir / "stream.jsonl"
        self.stream.write_text("".join(json.dumps(event) + "\n" for event in EVENTS))
        (self.dir / "stream-times.jsonl").write_text(
            "".join(json.dumps({"line": n, "t_ms": t}) + "\n" for n, t in enumerate(TIMES, start=1))
        )

    def test_tool_latency_tool_wait_and_model_time(self):
        record = summarize(self.stream)

        latency = {call["id"]: (call["name"], call["latency_ms"]) for call in record["tool_calls"]}
        self.assertEqual(latency["g1"], ("mcp__doclens__get_status", 600))
        self.assertEqual(latency["s1"], ("mcp__doclens__search_docs", 1000))
        self.assertEqual(latency["g2"][1], 200)
        timing = record["timing"]
        self.assertEqual(timing["first_tool_call_ms"], 2000)
        # 600 + union of [4000, 5000] and [4100, 4300]
        self.assertEqual(timing["tool_wait_ms"], 1600)
        self.assertEqual(timing["model_ms"], 9100 - 500 - 1600)
        self.assertEqual(timing["unanswered_tool_calls"], [])

    def test_mcp_readiness_is_the_first_ready_get_status_result(self):
        timing = summarize(self.stream)["timing"]

        self.assertEqual(timing["mcp_ready_ms"], 4300)
        self.assertEqual(timing["get_status_calls"], 2)

    def test_input_breakdown_follows_phase_0(self):
        breakdown = summarize(self.stream)["input_breakdown"]

        self.assertEqual(breakdown["context_per_call"], [1010, 1105, 1155])
        self.assertEqual(breakdown["main_input"], 3270)
        self.assertEqual(breakdown["instructions"], 1010 * 3)
        self.assertEqual(breakdown["growth"], 95 * 2 + 50 * 1)
        self.assertEqual(breakdown["other_models"], ["claude-haiku-5-5"])
        self.assertEqual(breakdown["other_model_input"], 300)
        self.assertEqual(breakdown["check_vs_result_usage"], 0)

    def test_no_times_file_gives_null_with_reason(self):
        (self.dir / "stream-times.jsonl").unlink()

        record = summarize(self.stream)

        self.assertIsNone(record["timing"])
        self.assertIn("timing", record["null_reasons"])
        self.assertIsNone(record["tool_calls"][0]["latency_ms"])

    def test_no_ready_status_gives_null_with_reason(self):
        not_ready = EVENTS[:5] + EVENTS[6:]
        self.stream.write_text("".join(json.dumps(event) + "\n" for event in not_ready))

        record = summarize(self.stream)

        self.assertIsNone(record["timing"]["mcp_ready_ms"])
        self.assertIn("timing.mcp_ready_ms", record["null_reasons"])

    def test_union_of_intervals(self):
        self.assertEqual(union_ms([]), 0)
        self.assertEqual(union_ms([(0, 10), (5, 20), (30, 40)]), 30)


class StreamCopyTests(unittest.TestCase):
    def setUp(self):
        self.out = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.out)

    def test_lines_are_copied_unchanged_with_receive_times(self):
        script = "import sys, time; print('{\"a\": 1}', flush=True); time.sleep(0.2); sys.stdout.write('tail')"

        wall_ms, timed_out, code = run_case.run(
            [sys.executable, "-c", script], self.out, dict(os.environ), self.out, timeout=30
        )

        self.assertEqual((timed_out, code), (False, 0))
        self.assertEqual((self.out / "stream.jsonl").read_bytes(), b'{"a": 1}\ntail')
        times = [json.loads(line) for line in (self.out / "stream-times.jsonl").read_text().splitlines()]
        self.assertEqual([entry["line"] for entry in times], [1, 2])
        self.assertGreaterEqual(times[1]["t_ms"] - times[0]["t_ms"], 150)
        self.assertGreaterEqual(wall_ms, times[1]["t_ms"])

    def test_timeout_kills_the_process(self):
        wall_ms, timed_out, _ = run_case.run(
            [sys.executable, "-c", "import time; print('x', flush=True); time.sleep(60)"],
            self.out,
            dict(os.environ),
            self.out,
            timeout=1,
        )

        self.assertTrue(timed_out)
        self.assertLess(wall_ms, 20000)
        self.assertEqual((self.out / "stream.jsonl").read_text(), "x\n")


if __name__ == "__main__":
    unittest.main()
