import contextlib
import io
import json
import os
import shutil
import stat
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import gate_batch  # noqa: E402
import judge  # noqa: E402
import seal  # noqa: E402
from run_case import USAGE_LIMIT_EXIT  # noqa: E402

# Answer side: the mode file says how the fake run ends
FAKE_RUN_CASE = """
import argparse, json, sys
from pathlib import Path
parser = argparse.ArgumentParser()
for name in ("--run-id", "--runs-root", "--question-id", "--case"):
    parser.add_argument(name)
parser.add_argument("--repetition", type=int)
args, _ = parser.parse_known_args()
mode = (Path(__file__).parent / "answer-mode").read_text().strip()
out = Path(args.runs_root) / args.run_id / "out"
out.mkdir(parents=True)
record = {"run_id": args.run_id, "question_id": args.question_id, "case": args.case, "status": "success"}
if mode == "limit":
    record |= {"status": "error", "error_text": "You've hit your limit · resets 3pm (Asia/Seoul)"}
elif mode == "429":
    record["status"] = "instrumentation_error"
    (out / "stderr.txt").write_text('API Error: 429 {"type":"error","error":{"type":"rate_limit_error"}}')
elif mode == "crash":
    record |= {"status": "error", "error_text": "MCP server failed to start"}
else:
    (out / "answer.md").write_text("answer")
(out / "record.json").write_text(json.dumps(record))
print(json.dumps({"run_id": args.run_id, "status": record["status"]}))
"""

FAKE_JUDGE = """
import json, sys
from pathlib import Path
if (Path(__file__).parent / "judge-mode").read_text().strip() == "limit":
    print("usage limit, not graded", file=sys.stderr)
    sys.exit(75)
root = Path(sys.argv[1])
run_id = sys.argv[sys.argv.index("--runs") + 1]
for n in (1, 2):
    (root / run_id / "out" / f"judge-{n}.json").write_text(json.dumps({"run_id": run_id, "status": "ok"}))
"""

# Judge side: a fake claude CLI for judge.py
FAKE_CLAUDE = """#!/usr/bin/env python3
import json, sys
from pathlib import Path
sys.stdin.read()
mode = (Path(__file__).parent / "claude-mode").read_text().strip()
if mode == "limit":
    print(json.dumps({"is_error": True, "subtype": "success", "result": "You've hit your limit · resets 3pm"}))
elif mode == "429":
    print('API Error: 429 {"type":"error","error":{"type":"rate_limit_error","message":"Too Many Requests"}}', file=sys.stderr)
    sys.exit(1)
else:
    print(json.dumps({"is_error": False, "subtype": "success", "result": (Path(__file__).parent / "verdict.json").read_text()}))
"""

RUBRIC = {
    "question_id": "X01",
    "facts": [{"fact_id": "N1", "statement": "s", "basis": {"kind": "pack", "section_id": "sha256:aa"}}],
    "mandatory": [{"item_id": "M1", "fact_ids": ["N1"]}],
    "conditional": [],
    "optional": [],
    "critical_errors": ["e"],
    "version_mixing_errors": ["v"],
    "notes": [],
}

VERDICT = {
    "items": [{"item_id": "M1", "applies": True, "score": 2}],
    "citations": [],
    "version_mixing": [],
    "critical_errors": [],
    "completion": "answered",
}

QUESTIONS = [
    {"question_id": "Q1", "family_id": "F1", "user_input": "q1", "project_version": "4.1.2"},
    {"question_id": "Q2", "family_id": "F2", "user_input": "q2", "project_version": "4.1.2"},
]


class TempDirTest(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(self.cleanup)
        config = self.dir / "config"
        config.mkdir()
        patch = mock.patch.dict(os.environ, {"CLAUDE_CONFIG_DIR": str(config)})
        patch.start()
        self.addCleanup(patch.stop)
        os.environ.pop("ANTHROPIC_API_KEY", None)

    def cleanup(self):
        if self.dir.exists():
            seal.writable(self.dir)
            shutil.rmtree(self.dir)


class GateBatchUsageLimitTests(TempDirTest):
    def setUp(self):
        super().setUp()
        self.root = self.dir / "gate"
        self.scripts = self.dir / "scripts"
        self.scripts.mkdir()
        (self.scripts / "run_case.py").write_text(FAKE_RUN_CASE)
        (self.scripts / "judge.py").write_text(FAKE_JUDGE)
        self.mode("ok", "ok")
        self.questions = self.dir / "questions.jsonl"
        self.questions.write_text("".join(json.dumps(q) + "\n" for q in QUESTIONS))
        self.split = self.dir / "split-seed.txt"
        self.split.write_text(json.dumps({"confirm": ["F1"], "dev": ["F2"]}))
        for name, path in (("RUN_CASE", "run_case.py"), ("JUDGE", "judge.py")):
            patch = mock.patch.object(gate_batch, name, self.scripts / path)
            patch.start()
            self.addCleanup(patch.stop)

    def mode(self, answer, grading):
        (self.scripts / "answer-mode").write_text(answer)
        (self.scripts / "judge-mode").write_text(grading)

    def batch(self, ids):
        with contextlib.redirect_stdout(io.StringIO()):
            gate_batch.main(
                [
                    "pilot",
                    str(self.questions),
                    "--ids",
                    ids,
                    "--split",
                    str(self.split),
                    "--cases",
                    "Bp",
                    "--seed",
                    "1",
                    "--judge=",
                    "--gate-root",
                    str(self.root),
                ]
            )

    def kept(self, run_id):
        return (self.root / "dev" / "gate" / "pilot-dev" / run_id).exists() or seal.sealed_path(
            self.root / "sealed", "gate/pilot-confirm", run_id
        ).exists()

    def test_answer_limit_records_nothing_stops_and_runs_again_on_resume(self):
        for answer_mode, ids, run_id in (("limit", "Q2", "Q2-cBp-r1"), ("429", "Q1", "Q1-cBp-r1")):
            with self.subTest(answer_mode=answer_mode):
                self.mode(answer_mode, "ok")
                with self.assertRaises(SystemExit) as stopped:
                    self.batch(ids)
                self.assertEqual(stopped.exception.code, USAGE_LIMIT_EXIT)
                self.assertFalse(self.kept(run_id))
                self.assertFalse(any((self.root / "active").iterdir()))
                self.assertFalse(any((self.root / "harness").iterdir()))
                self.assertIn(f"{run_id} answer hit a usage limit", (self.root / "pilot.log").read_text())

                self.mode("ok", "ok")
                self.batch(ids)
                self.assertTrue(self.kept(run_id))

    def test_judge_limit_leaves_the_run_ungraded_and_grades_it_on_resume(self):
        self.mode("ok", "limit")
        with self.assertRaises(SystemExit) as stopped:
            self.batch("Q1")
        self.assertEqual(stopped.exception.code, USAGE_LIMIT_EXIT)
        run_dir = self.root / "active" / "Q1-cBp-r1"
        self.assertTrue((run_dir / "out" / "answer.md").exists())
        self.assertFalse((run_dir / "out" / "judge-1.json").exists())
        self.assertTrue((self.root / "harness" / "Q1-cBp-r1" / gate_batch.JUDGE_PENDING).exists())
        self.assertFalse(self.kept("Q1-cBp-r1"))

        self.mode("crash", "ok")  # the answer is not made again on resume
        self.batch("Q1")
        sealed = seal.sealed_path(self.root / "sealed", "gate/pilot-confirm", "Q1-cBp-r1")
        self.assertTrue(seal.verify(sealed))
        self.assertTrue((sealed / "out" / "judge-1.json").exists())
        self.assertTrue((sealed / "out" / "answer.md").exists())
        self.assertFalse((sealed / "harness" / gate_batch.JUDGE_PENDING).exists())
        self.assertFalse(any((self.root / "active").iterdir()))

    def test_other_failures_are_still_recorded(self):
        self.mode("crash", "ok")
        self.batch("Q2")
        self.assertTrue(self.kept("Q2-cBp-r1"))


class JudgeUsageLimitTests(TempDirTest):
    def setUp(self):
        super().setUp()
        self.runs = self.dir / "runs"
        out = self.runs / "X01-cBp-r1" / "out"
        out.mkdir(parents=True)
        (out / "record.json").write_text(json.dumps({"run_id": "X01-cBp-r1", "question_id": "X01", "status": "success"}))
        (out / "answer.md").write_text("answer\n")
        self.bin = self.dir / "bin"
        self.bin.mkdir()
        self.claude = self.bin / "claude"
        self.claude.write_text(FAKE_CLAUDE)
        self.claude.chmod(self.claude.stat().st_mode | stat.S_IEXEC)
        (self.bin / "verdict.json").write_text(json.dumps(VERDICT))
        self.files = {}
        for name, rows in (("questions", [{"question_id": "X01", "user_input": "q?"}]), ("rubrics", [RUBRIC])):
            self.files[name] = self.dir / f"{name}.jsonl"
            self.files[name].write_text("".join(json.dumps(row) + "\n" for row in rows))
        self.files["policy"] = self.dir / "policy.json"
        self.files["policy"].write_text("{}")

    def grade(self, mode):
        (self.bin / "claude-mode").write_text(mode)
        argv = [str(self.runs), "--claude", str(self.claude)]
        for name, path in self.files.items():
            argv += [f"--{name}", str(path)]
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            judge.main(argv)

    def test_limit_is_not_a_judge_error_and_is_graded_after_the_reset(self):
        out = self.runs / "X01-cBp-r1" / "out"
        for mode in ("limit", "429"):
            with self.subTest(mode=mode):
                with self.assertRaises(SystemExit) as stopped:
                    self.grade(mode)
                self.assertEqual(stopped.exception.code, USAGE_LIMIT_EXIT)
                self.assertEqual(sorted(out.glob("judge-*.json")), [])

        self.grade("ok")
        for n in (1, 2):
            self.assertEqual(json.loads((out / f"judge-{n}.json").read_text())["status"], "ok")


if __name__ == "__main__":
    unittest.main()
