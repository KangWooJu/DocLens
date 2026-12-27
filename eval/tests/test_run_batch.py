import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import run_batch  # noqa: E402

FIXTURE = Path(__file__).parent / "fixtures" / "case2-stream.jsonl"

QUESTIONS = [
    {"question_id": "T01", "user_input": "q1", "project_version": "4.1.2", "project_dependencies": []},
    {"question_id": "T22", "user_input": "q22", "project_version": None, "project_dependencies": []},
    {
        "question_id": "T23",
        "user_input": "q23",
        "project_version": "4.1.2",
        "project_dependencies": ["spring-boot-starter-jdbc"],
    },
]


class RunBatchTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dir)
        self.questions = self.dir / "questions.jsonl"
        self.questions.write_text("".join(json.dumps(q, ensure_ascii=False) + "\n" for q in QUESTIONS))
        self.root = self.dir / "runs"

    def test_order_is_complete_and_fixed_by_the_seed(self):
        first = run_batch.plan(QUESTIONS, ["1", "2", "3"], 3, seed=7)
        again = run_batch.plan(QUESTIONS, ["1", "2", "3"], 3, seed=7)
        other = run_batch.plan(QUESTIONS, ["1", "2", "3"], 3, seed=8)

        self.assertEqual(len(first), 27)
        self.assertEqual(len({entry["run_id"] for entry in first}), 27)
        self.assertEqual(first, again)
        self.assertNotEqual(first, other)

    def test_question_version_and_dependencies_reach_run_case(self):
        entry = {"run_id": "T22-c1-r1", "case": "1", "repetition": 1}

        no_version = run_batch.run_case_args(QUESTIONS[1], entry, self.root, [])
        with_dependency = run_batch.run_case_args(QUESTIONS[2], entry, self.root, ["--jar", "/x.jar"])

        self.assertEqual(no_version[no_version.index("--boot-version") + 1], "none")
        self.assertNotIn("--dependency", no_version)
        self.assertEqual(with_dependency[with_dependency.index("--dependency") + 1], "spring-boot-starter-jdbc")
        self.assertEqual(with_dependency[-2:], ["--jar", "/x.jar"])

    def test_unknown_id_stops(self):
        with self.assertRaises(SystemExit):
            run_batch.load_questions(self.questions, ["T99"])

    def run_main(self, done_ids):
        """main with run_case.py replaced; records exist for done_ids, returns the run ids it started"""
        for run_id in done_ids:
            out = self.root / run_id / "out"
            out.mkdir(parents=True)
            (out / "record.json").write_text("{}")
        started = []

        def fake_run(cmd, **kwargs):
            started.append(cmd[cmd.index("--run-id") + 1])
            out = self.root / started[-1] / "out"
            out.mkdir(parents=True)
            (out / "record.json").write_text("{}")
            summary = {"run_id": started[-1], "status": "success", "wall_ms": 1, "total_cost_usd_estimate": 0.1}
            return subprocess.CompletedProcess(cmd, 0, json.dumps(summary) + "\n", "")

        argv = [str(self.questions), "--ids", "T01,T22", "--cases", "1,2", "--repetitions", "2"]
        argv += ["--seed", "3", "--runs-root", str(self.root), "--timeout", "900"]
        with (
            mock.patch.object(run_batch, "child_env", return_value={}),
            mock.patch.object(run_batch, "command_output", return_value=None),
            mock.patch.object(run_batch.subprocess, "run", side_effect=fake_run),
            mock.patch("builtins.print"),
        ):
            run_batch.main(argv)
        return started

    def test_resume_skips_runs_with_a_record_and_keeps_the_order(self):
        order = [entry["run_id"] for entry in run_batch.plan(QUESTIONS[:2], ["1", "2"], 2, seed=3)]
        self.root.mkdir()

        started = self.run_main(order[:3])

        self.assertEqual(started, order[3:])
        batch = json.loads((self.root / "batch.json").read_text())
        self.assertEqual([entry["run_id"] for entry in batch["order"]], order)
        self.assertEqual(batch["seed"], 3)
        self.assertIn("--timeout", batch["passthrough"])
        self.assertEqual(len((self.root / "batch.log").read_text().splitlines()), 8)

    def test_second_call_resumes_and_records_the_resume(self):
        self.root.mkdir()
        self.run_main([])
        started = self.run_main([])

        self.assertEqual(started, [])
        self.assertEqual(len(json.loads((self.root / "batch.json").read_text())["resumed"]), 1)

    def test_incomplete_run_dir_is_moved_aside(self):
        order = [entry["run_id"] for entry in run_batch.plan(QUESTIONS[:2], ["1", "2"], 2, seed=3)]
        (self.root / order[0] / "project").mkdir(parents=True)

        started = self.run_main([])

        self.assertEqual(started[0], order[0])
        self.assertEqual(len(list(self.root.glob(f"{order[0]}.incomplete-*"))), 1)

    def finished_run(self, run_id, stream):
        """A run dir of a finished claude process whose record was not written"""
        out = self.root / run_id / "out"
        out.mkdir(parents=True)
        (out / "stream.jsonl").write_text(stream)
        base = {"run_id": run_id, "case": "2", "timed_out": False, "exit_code": 0, "wall_ms": 21000}
        (out / "run.json").write_text(json.dumps(base | {"configuration": {"final_answer_guard": None}}))
        return out

    def test_finished_run_gets_its_record_from_the_stream_without_a_new_answer(self):
        order = [entry["run_id"] for entry in run_batch.plan(QUESTIONS[:2], ["1", "2"], 2, seed=3)]
        out = self.finished_run(order[0], FIXTURE.read_text())

        started = self.run_main([])

        self.assertEqual(started, order[1:])
        record = json.loads((out / "record.json").read_text())
        self.assertEqual((record["status"], record["wall_ms"]), ("success", 21000))
        self.assertTrue((out / "answer.md").read_text())

    def test_failed_recording_keeps_the_answer_and_the_batch_goes_on(self):
        order = [entry["run_id"] for entry in run_batch.plan(QUESTIONS[:2], ["1", "2"], 2, seed=3)]
        out = self.finished_run(order[0], FIXTURE.read_text().replace('"modelUsage"', '"renamedUsage"'))

        started = self.run_main([])

        self.assertEqual(started, order[1:])
        self.assertFalse((out / "record.json").exists())
        self.assertTrue((out / "stream.jsonl").exists())
        self.assertIn("model_usage_total not read", (self.root / "batch.log").read_text())

    def test_only_environment_failures_run_again(self):
        order = [entry["run_id"] for entry in run_batch.plan(QUESTIONS[:2], ["1", "2"], 2, seed=3)]
        records = [
            {"status": "error", "error_text": "API Error: 529 Overloaded"},
            {"status": "error", "error_text": "You've hit your session limit"},
            {"status": "success", "configuration": {"mcp": {"mcpServers": {"doclens": {}}}}},
            {"status": "timeout"},
            {"status": "empty_answer"},
            {"status": "success", "tool_calls": [{"name": "Glob", "is_error": True, "error_text": "Permission denied"}]},
        ]
        for run_id, record in zip(order, records):
            out = self.root / run_id / "out"
            out.mkdir(parents=True)
            (out / "record.json").write_text(json.dumps(record))

        started = self.run_main([])

        self.assertEqual(started, order[:3] + order[6:])
        self.assertEqual(len(list((self.root / ".environment-failures").iterdir())), 3)
        self.assertEqual(len(list(self.root.glob("*/out/record.json"))), len(order))


if __name__ == "__main__":
    unittest.main()
