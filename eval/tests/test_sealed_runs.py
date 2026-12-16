import contextlib
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import analyze_sealed  # noqa: E402
import gate_batch  # noqa: E402
import seal  # noqa: E402

FAKE_RUN_CASE = """
import argparse, json, sys
from pathlib import Path
parser = argparse.ArgumentParser()
for name in ("--run-id", "--runs-root", "--question-id", "--case"):
    parser.add_argument(name)
parser.add_argument("--repetition", type=int)
args, _ = parser.parse_known_args()
out = Path(args.runs_root) / args.run_id / "out"
out.mkdir(parents=True)
(out / "answer.md").write_text("ANSWER-LEAK " + args.run_id)
record = {
    "run_id": args.run_id, "question_id": args.question_id, "case": args.case, "repetition": args.repetition,
    "status": "success", "init": {"model": "m", "mcp_servers": {}},
    "configuration": {"claude_version": "v", "disable_autoupdater": "1"},
    "tool_calls": [], "fallbacks": {}, "total_cost_usd_estimate": 0.1,
}
(out / "record.json").write_text(json.dumps(record))
print(json.dumps({"run_id": args.run_id, "status": "success", "note": "SCORE-LEAK"}))
print("STDERR-LEAK", file=sys.stderr)
"""

FAKE_JUDGE = """
import json, sys
from pathlib import Path
root = Path(sys.argv[1])
only = sys.argv[sys.argv.index("--runs") + 1].split(",") if "--runs" in sys.argv else None
score = next((float(arg[6:]) for arg in sys.argv if arg.startswith("score=")), 0.5)
for record in root.glob("*/out/record.json"):
    run_id = record.parent.parent.name
    if only and run_id not in only:
        continue
    for n in (1, 2):
        result = {"run_id": run_id, "status": "ok", "required_score": score, "version_mixing_count": 0}
        (record.parent / f"judge-{n}.json").write_text(json.dumps(result))
    print(f"{run_id} required={score} JUDGE-LEAK")
"""

QUESTIONS = [
    {"question_id": "Q1", "family_id": "F1", "user_input": "q1", "project_version": "4.1.2"},
    {"question_id": "Q2", "family_id": "F2", "user_input": "q2", "project_version": "4.1.2"},
]


class SealedRunTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(self.cleanup)
        self.root = self.dir / "gate"
        scripts = self.dir / "scripts"
        scripts.mkdir()
        (scripts / "run_case.py").write_text(FAKE_RUN_CASE)
        (scripts / "judge.py").write_text(FAKE_JUDGE)
        self.questions = self.dir / "questions.jsonl"
        self.questions.write_text("".join(json.dumps(q) + "\n" for q in QUESTIONS))
        self.split = self.dir / "split-seed.txt"
        self.split.write_text(json.dumps({"confirm": ["F1"], "dev": ["F2"]}))
        config = self.dir / "config"
        config.mkdir()
        patches = [
            mock.patch.object(gate_batch, "RUN_CASE", scripts / "run_case.py"),
            mock.patch.object(gate_batch, "JUDGE", scripts / "judge.py"),
            mock.patch.object(analyze_sealed, "JUDGE", scripts / "judge.py"),
            mock.patch.dict(os.environ, {"CLAUDE_CONFIG_DIR": str(config)}),
        ]
        for patch in patches:
            patch.start()
            self.addCleanup(patch.stop)
        os.environ.pop("ANTHROPIC_API_KEY", None)

    def cleanup(self):
        if self.dir.exists():
            seal.writable(self.dir)
            shutil.rmtree(self.dir)

    def batch(self, *argv):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            gate_batch.main(
                [*argv, "--split", str(self.split), "--cases", "Bp", "--seed", "1", "--judge=", "--gate-root", str(self.root)]
            )
        return output.getvalue()

    def test_mixed_pilot_seals_confirm_runs_at_once_and_routes_their_output(self):
        printed = self.batch("pilot", str(self.questions))
        log = (self.root / "pilot.log").read_text()

        confirm_line = next(line for line in printed.splitlines() if line.startswith("Q1-cBp-r1"))
        self.assertEqual(confirm_line, "Q1-cBp-r1 run_case exit 0, judge exit 0")
        for leak in ("SCORE-LEAK", "STDERR-LEAK", "JUDGE-LEAK", "ANSWER-LEAK", "required="):
            self.assertNotIn(leak, confirm_line)
            self.assertNotIn(leak, next(line for line in log.splitlines() if line.startswith("Q1")))
        # Dev runs print as before
        self.assertIn("SCORE-LEAK", next(line for line in printed.splitlines() if line.startswith("Q2-cBp-r1")))

        sealed = self.root / "sealed" / "gate" / "pilot-confirm" / "Q1-cBp-r1"
        self.assertTrue(seal.verify(sealed))
        self.assertIn("JUDGE-LEAK", (sealed / "harness" / "judge.out").read_text())
        self.assertFalse(os.access(sealed / "out" / "answer.md", os.W_OK))
        self.assertFalse(os.access(sealed, os.W_OK))
        self.assertTrue((self.root / "dev" / "gate" / "pilot-dev" / "Q2-cBp-r1" / "out" / "judge-1.json").exists())
        self.assertFalse(any((self.root / "active").iterdir()))
        self.assertFalse(any((self.root / "harness").iterdir()))

    def test_stage_guards(self):
        questions = {q["question_id"]: q for q in QUESTIONS}
        confirm_run = [{"run_id": "Q1-cBp-r1", "question_id": "Q1"}]
        dev_run = [{"run_id": "Q2-cBp-r1", "question_id": "Q2"}]
        refused = [
            ("strawman", confirm_run, None),
            ("gate-confirm", dev_run, ["Q2-cBp-r1"]),
            ("gate-confirm", confirm_run, None),
            ("gate-confirm", confirm_run, ["Q1-cBp-r2"]),
        ]
        for stage, order, listed in refused:
            with self.subTest(stage=stage, order=order), self.assertRaises(SystemExit):
                gate_batch.check_stage(stage, order, questions, {"F1"}, self.root, listed)
        gate_batch.check_stage("gate-confirm", confirm_run, questions, {"F1"}, self.root, ["Q1-cBp-r1"])

        index = self.root / "sealed" / "gate" / "confirm" / seal.INDEX
        index.parent.mkdir(parents=True)
        index.write_text("")
        with self.assertRaises(SystemExit):
            gate_batch.check_stage("gate-confirm", confirm_run, questions, {"F1"}, self.root, ["Q1-cBp-r1"])
        rerun = [{"run_id": "Q1-cBp-r1-rerun1", "question_id": "Q1"}]
        gate_batch.check_stage("gate-confirm", rerun, questions, {"F1"}, self.root, ["Q1-cBp-r1"])
        rerun_folder = seal.sealed_path(self.root / "sealed", "gate/confirm", "Q1-cBp-r1-rerun1").parent
        self.assertEqual(rerun_folder.name, "rerun-1")
        rerun_folder.mkdir()
        (rerun_folder / seal.INDEX).write_text("")
        with self.assertRaises(SystemExit):
            gate_batch.check_stage("gate-confirm", rerun, questions, {"F1"}, self.root, ["Q1-cBp-r1"])

    def test_seal_list_index_and_tamper_check(self):
        self.batch("pilot", str(self.questions))
        stage = self.root / "sealed" / "gate" / "pilot-confirm"
        index_sha = seal.write_index(stage)
        self.assertEqual(index_sha, seal.sha256(stage / seal.INDEX))
        with self.assertRaises(FileExistsError):
            seal.write_index(stage)
        answer = stage / "Q1-cBp-r1" / "out" / "answer.md"
        seal.writable(stage / "Q1-cBp-r1")
        answer.write_text("changed")
        self.assertFalse(seal.verify(stage / "Q1-cBp-r1"))
        rubrics = self.write_rubrics()
        with self.assertRaises(SystemExit):
            analyze_sealed.analyze("gate/pilot-confirm", self.root, rubrics, {"model": "m", "claude_version": "v"})

    def write_rubrics(self):
        path = self.dir / "rubrics.jsonl"
        rows = [
            {
                "question_id": q["question_id"],
                "family_id": q["family_id"],
                "metadata_only": False,
                "project_version": "4.1.2",
                "version_pair": {"from": "3.5.16", "to": "4.1.2"},
            }
            for q in QUESTIONS
        ]
        path.write_text("".join(json.dumps(row) + "\n" for row in rows))
        return path

    def test_analysis_prints_aggregates_only_and_rescore_keeps_the_source_seal(self):
        self.batch("pilot", str(self.questions))
        stage = self.root / "sealed" / "gate" / "pilot-confirm"
        seal.write_index(stage)
        source_list = (stage / "Q1-cBp-r1" / seal.SEALED_LIST).read_text()
        rubrics = self.write_rubrics()
        freeze = self.dir / "freeze.json"
        freeze.write_text(json.dumps({"model": "m", "claude_version": "v"}))
        policy = self.dir / "policy.json"
        policy.write_text("{}")

        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            analyze_sealed.main(
                ["gate/pilot-confirm", "--rubrics", str(rubrics), "--freeze", str(freeze), "--gate-root", str(self.root)]
            )
        result = json.loads(output.getvalue())
        self.assertEqual(result["arms"]["Bp"]["runs"], 1)
        self.assertEqual(result["arms"]["Bp"]["invalid_after_rerun"], 0)
        self.assertNotIn("Q1", output.getvalue())

        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            analyze_sealed.main(
                [
                    "gate/pilot-confirm",
                    "--rescore",
                    "--questions",
                    str(self.questions),
                    "--rubrics",
                    str(rubrics),
                    "--policy",
                    str(policy),
                    "--judge-option=score=0.25",
                    "--freeze",
                    str(freeze),
                    "--gate-root",
                    str(self.root),
                    "--gate-report",
                ]
            )
        printed = output.getvalue()
        self.assertNotIn("Q1", printed)
        self.assertNotIn("JUDGE-LEAK", printed)
        result = json.loads(printed)
        self.assertEqual(result["rescore"]["folder"], "gate/pilot-confirm-rescore-1")
        target = self.root / "sealed" / "gate" / "pilot-confirm-rescore-1"
        self.assertTrue(seal.verify(target / "Q1-cBp-r1"))
        self.assertTrue((target / seal.INDEX).exists())
        rescored = json.loads((target / "Q1-cBp-r1" / "out" / "judge-1.json").read_text())
        self.assertEqual(rescored["required_score"], 0.25)
        info = json.loads((target / "RESCORE.json").read_text())
        self.assertEqual(info["gold_sha256"], seal.sha256(rubrics))
        self.assertEqual(info["policy_sha256"], seal.sha256(policy))
        self.assertEqual((stage / "Q1-cBp-r1" / seal.SEALED_LIST).read_text(), source_list)
        self.assertTrue(seal.verify(stage / "Q1-cBp-r1"))
        self.assertIn("pilot_confirm", result)


if __name__ == "__main__":
    unittest.main()
