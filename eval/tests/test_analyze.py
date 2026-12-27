import json
import random
import shutil
import sys
import tempfile
import unittest
import unittest.mock
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import analyze as analyze_module  # noqa: E402
from analyze import (  # noqa: E402
    analyze,
    bootstrap_ci,
    hedge_counts,
    judge_agreement,
    wilcoxon_signed_rank,
)


def run(question, case, repetition, required, wall_s):
    judge = {"pass": 1, "status": "ok", "required_score": required, "items": [], "completion": "answered"}
    metrics = {"required_score": required, "wall_s": wall_s}
    return {"question_id": question, "case": case, "repetition": repetition, "metrics": metrics, "judges": [judge]}


class WilcoxonTests(unittest.TestCase):
    def test_exact_p_value_by_hand(self):
        # |d| ranks 1..4, W+ = 2 + 3 + 4 = 9; subsets of {1, 2, 3, 4} with sum >= 9: {2, 3, 4}, {1, 2, 3, 4}
        result = wilcoxon_signed_rank([1.5, -0.5, 2, 3, 0])

        self.assertEqual(result["n"], 4)
        self.assertEqual((result["w_plus"], result["w_minus"]), (9, 1))
        self.assertAlmostEqual(result["p_value"], 2 * 2 / 16)
        self.assertAlmostEqual(result["rank_biserial"], 0.8)

    def test_ties_get_average_ranks(self):
        # |d| 1, 1, 2, 3 -> ranks 1.5, 1.5, 3, 4, W+ = 7; 5 of 16 sign sets reach >= 7: {3, 4}, {1.5, 1.5, 4},
        # {1.5, 3, 4} twice, all four
        result = wilcoxon_signed_rank([1, 1, -2, 3])

        self.assertEqual(result["w_plus"], 7)
        self.assertAlmostEqual(result["p_value"], 2 * 5 / 16)

    def test_all_zero_differences_give_no_test(self):
        self.assertIsNone(wilcoxon_signed_rank([0, 0])["p_value"])


class AnalyzeTests(unittest.TestCase):
    def test_bootstrap_is_fixed_by_the_seed(self):
        diffs = [0.1, -0.2, 0.4, 0.3, 0.0, 0.25]

        first = bootstrap_ci(diffs, random.Random(5), 2000)
        again = bootstrap_ci(diffs, random.Random(5), 2000)

        self.assertEqual(first, again)
        self.assertLess(first[0], sum(diffs) / len(diffs))
        self.assertGreater(first[1], sum(diffs) / len(diffs))

    def test_questions_weigh_the_same_whatever_their_repetitions(self):
        runs = [
            run("Q1", "1", 1, 0.0, 10),
            run("Q1", "1", 2, 1.0, 30),
            run("Q2", "1", 1, 1.0, 20),
            run("Q1", "3", 1, 1.0, 5),
            run("Q2", "3", 1, 1.0, 5),
        ]

        analysis = analyze(runs, seed=1, resamples=200)

        self.assertEqual(analysis["per_case"]["1"]["required_score"]["mean"], 0.75)
        self.assertEqual(analysis["per_case"]["1"]["wall_s"]["mean"], 20)
        comparison = next(
            row for row in analysis["comparisons"] if row["pair"] == "3v1" and row["metric"] == "required_score"
        )
        self.assertEqual((comparison["questions"], comparison["mean_diff"]), (2, 0.25))
        q1 = next(row for row in analysis["per_question_case"] if row["question_id"] == "Q1" and row["case"] == "1")
        self.assertAlmostEqual(q1["metrics"]["wall_s"]["cv"], 14.142135623730951 / 20)

    def test_judge_agreement_between_passes(self):
        items_1 = [{"item_id": "M1", "applies": True, "score": 2}, {"item_id": "M2", "applies": True, "score": 1}]
        items_2 = [{"item_id": "M1", "applies": True, "score": 2}, {"item_id": "M2", "applies": True, "score": 0}]
        judges = [
            {"pass": 1, "status": "ok", "items": items_1, "required_score": 0.75},
            {"pass": 2, "status": "ok", "items": items_2, "required_score": 0.5},
        ]

        agreement = judge_agreement([{"judges": judges}])

        self.assertEqual(agreement["item_agreement"], 0.5)
        self.assertEqual(agreement["required_score_mean_abs_diff"], 0.25)


class CoverageTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        self.ids = [f"Q1-c1-r{repetition}" for repetition in range(1, 6)]
        order = [{"run_id": run_id, "question_id": "Q1", "case": "1", "repetition": 1} for run_id in self.ids]
        (self.root / "batch.json").write_text(json.dumps({"order": order}))
        for run_id in self.ids:
            self.write_run(run_id)

    def write_run(self, run_id, graded=True, **change):
        out = self.root / run_id / "out"
        out.mkdir(parents=True, exist_ok=True)
        record = {"run_id": run_id, "question_id": "Q1", "case": "1", "status": "success", "wall_ms": 1000} | change
        (out / "record.json").write_text(json.dumps(record))
        if graded:
            judge = {"pass": 1, "status": "ok", "required_score": 1.0, "items": [], "completion": "answered"}
            (out / "judge-1.json").write_text(json.dumps(judge))

    def analyzed(self):
        with unittest.mock.patch("builtins.print"):
            analyze_module.main([str(self.root), "--bootstrap", "10"])
        return json.loads((self.root / "analysis.json").read_text()), (self.root / "analysis.md").read_text()

    def test_every_run_there_is_complete(self):
        analysis, text = self.analyzed()

        self.assertTrue(analysis["complete"])
        self.assertIn("Complete: every planned run", text)

    def test_missing_runs_are_listed_first_and_the_rest_is_analyzed(self):
        shutil.rmtree(self.root / self.ids[0])
        (self.root / self.ids[1] / "out" / "record.json").unlink()
        (self.root / self.ids[2] / "out" / "record.json").rename(self.root / self.ids[2] / "out" / "run.json")
        shutil.rmtree(self.root / self.ids[3])
        self.write_run(self.ids[3], graded=False)

        analysis, text = self.analyzed()

        self.assertFalse(analysis["complete"])
        reasons = {run["run_id"]: run["reason"] for run in analysis["missing_runs"]}
        self.assertEqual(reasons[self.ids[0]], "not run")
        self.assertEqual(reasons[self.ids[1]], "not finished")
        self.assertEqual(reasons[self.ids[2]], "recording failed, the answer is kept")
        self.assertEqual(reasons[self.ids[3]], "not graded, no scores")
        self.assertNotIn(self.ids[4], reasons)
        self.assertEqual(analysis["per_case"]["1"]["required_score"]["mean"], 1.0)
        self.assertLess(text.index("INCOMPLETE RESULT: 4 planned runs"), text.index("| Metric |"))

    def test_environment_failure_makes_the_result_incomplete(self):
        self.write_run(self.ids[0], status="error", error_text="API Error: 529 Overloaded")

        analysis, _ = self.analyzed()

        self.assertIn("environment failure (api_error)", analysis["missing_runs"][0]["reason"])

    def test_without_a_plan_missing_runs_are_unknown(self):
        (self.root / "batch.json").unlink()

        analysis, text = self.analyzed()

        self.assertIsNone(analysis["complete"])
        self.assertIn("No batch.json", text)

    def test_refusals_and_skipped_shapes_are_counted(self):
        refusal = {"tool": "Glob", "reason": "Permission denied"}
        self.write_run(self.ids[0], tool_refusals=[refusal, refusal], unknown_events={"unknown event x": {"count": 2}})
        self.write_run(self.ids[1], tool_refusals=[refusal], unknown_events={"unknown event x": {"count": 1}})

        analysis, text = self.analyzed()

        expected = {"case": "1", "tool": "Glob", "reason": "Permission denied", "calls": 3, "runs": 2}
        self.assertEqual(analysis["tool_refusals"], [expected])
        self.assertEqual(analysis["runs_without_refusal_record"], 3)
        self.assertIn("- 3x unknown event x", text)
        self.assertTrue(analysis["complete"])


if __name__ == "__main__":
    unittest.main()


class HedgeCountTests(unittest.TestCase):
    def test_counts_unverified_and_deferral_sentences(self):
        answer = (
            "기본값은 30m입니다. 4.1.2 문서로는 확인하지 못했습니다.\n"
            "이 값은 일반 지식에 따른 것입니다. 4.1.2 문서에서 직접 확인하세요.\n"
            "- 확인할 점(공식 문서로 미확인): 프로필별 설정\n"
            "```\n# 확인하지 못했습니다 inside code\n```\n"
            "It could not confirm the default."
        )

        self.assertEqual(hedge_counts(answer), (4, 2))

    def test_environment_checks_are_not_deferrals(self):
        self.assertEqual(hedge_counts("운영 DB의 Quartz 테이블 구조를 확인하세요. 문서 원본을 따로 확인했습니다."), (0, 0))

    def test_confirmed_statements_are_not_counted(self):
        self.assertEqual(hedge_counts("공식 문서에서 확인했습니다. 버전 확인 방법은 아래와 같습니다."), (0, 0))

    def test_missing_answer_gives_none(self):
        self.assertEqual(hedge_counts(None), (None, None))

