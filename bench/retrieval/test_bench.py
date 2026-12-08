"""Checks of the retrieval bench metrics, qrels and query set; synthetic data only, no server"""

import json
import tempfile
import unittest
from pathlib import Path

import bench


def basis(section):
    return {"kind": "pack", "section_id": section}


RUBRIC = {
    "question_id": "X1",
    "facts": [
        {"fact_id": "N1", "basis": basis("s1")},
        {"fact_id": "N2", "basis": basis("s2")},
        {"fact_id": "N3", "basis": {"kind": "web", "url": "https://example.com"}},
    ],
    "mandatory": [{"item_id": "M1", "fact_ids": ["N1"], "basis": [basis("s3")]}],
    "conditional": [{"item_id": "C1", "fact_ids": ["N2"], "basis": [basis("s1")]}],
    "optional": [{"item_id": "O1", "fact_ids": [], "basis": [basis("s4")]}],
}


class QrelsTests(unittest.TestCase):
    def test_mandatory_sections_get_grade_two_and_others_one(self):
        self.assertEqual(bench.qrels(RUBRIC), {"s1": 2, "s2": 1, "s3": 2, "s4": 1})

    def test_rubric_without_pack_basis_has_no_qrels(self):
        self.assertEqual(bench.qrels({"facts": [{"fact_id": "N1", "basis": {"kind": "web"}}]}), {})


class MetricTests(unittest.TestCase):
    def test_section_counts_once_at_its_best_rank(self):
        self.assertEqual(bench.sections_in_order(["a", "b", "a", "c", "b"]), ["a", "b", "c"])

    def test_perfect_ranking_scores_one(self):
        grades = {"a": 2, "b": 1}
        self.assertAlmostEqual(bench.ndcg(["a", "b", "x"], grades, 10), 1.0)
        self.assertEqual(bench.recall(["a", "b"], grades, 5), 1.0)
        self.assertEqual(bench.mrr(["a"], grades, 10), 1.0)

    def test_swapped_grades_lower_ndcg(self):
        grades = {"a": 2, "b": 1}
        self.assertLess(bench.ndcg(["b", "a"], grades, 10), 1.0)

    def test_hits_outside_cutoff_do_not_count(self):
        grades = {"a": 1}
        ranked = [f"x{i}" for i in range(10)] + ["a"]
        self.assertEqual(bench.mrr(ranked, grades, 10), 0.0)
        self.assertEqual(bench.recall(ranked, grades, 5), 0.0)
        self.assertEqual(bench.recall(ranked, grades, 20), 1.0)
        self.assertEqual(bench.ndcg(ranked, grades, 10), 0.0)

    def test_query_metrics_use_deduplicated_sections(self):
        metrics = bench.query_metrics(["x", "x", "a"], {"a": 1})
        self.assertEqual(metrics["mrr@10"], 0.5)

    def test_bootstrap_ci_brackets_the_mean_and_is_seeded(self):
        values = [0.0, 1.0] * 20
        low, high = bench.bootstrap_ci(values, 7, resamples=2000)
        self.assertLess(low, 0.5)
        self.assertGreater(high, 0.5)
        self.assertEqual(bench.bootstrap_ci(values, 7, resamples=2000), [low, high])

    def test_percentile_is_nearest_rank(self):
        self.assertEqual(bench.percentile(list(range(1, 101)), 0.95), 95)
        self.assertEqual(bench.percentile([5.0], 0.5), 5.0)


class CompareTests(unittest.TestCase):
    def test_randomization_test_separates_a_clear_shift_from_noise(self):
        self.assertLess(bench.paired_test([0.2] * 30, 1, permutations=2000), 0.01)
        self.assertGreater(bench.paired_test([0.1, -0.1] * 15, 1, permutations=2000), 0.5)

    def test_compare_pairs_queries_by_key(self):
        def run(values):
            return {"queries": [
                {"key": k, "question_id": k, "set": "orig", "qtype": "other", "lang": "ko", "metrics": {"ndcg@10": v}}
                for k, v in values.items()
            ]}

        result = bench.compare(run({"q1": 0.2, "q2": 0.5}), run({"q1": 0.4, "q2": 0.5, "q3": 1.0}), "ndcg@10", 1)
        self.assertEqual(result["all"]["n"], 2)
        self.assertAlmostEqual(result["all"]["mean_difference"], 0.1)
        self.assertEqual((result["all"]["better"], result["all"]["worse"]), (1, 0))

    def test_question_means_weigh_each_question_once(self):
        rows = [{"question_id": "X1", "metrics": {"m": 1.0}}] * 3 + [{"question_id": "X2", "metrics": {"m": 0.0}}]
        self.assertEqual(sorted(bench.question_means(rows, "m")), [0.0, 1.0])


class QuerySetTests(unittest.TestCase):
    def test_original_and_agent_queries_with_types_and_dedupe(self):
        questions = {
            "X1": {"question_id": "X1", "category": "B", "user_input": "합성 질문"},
            "X2": {"question_id": "X2", "category": "H", "user_input": "범위 밖 질문"},
        }
        rubrics = {"X1": RUBRIC, "X2": {"question_id": "X2", "facts": []}}
        pairs = [("X1", "server.port"), ("X1", "server.port"), ("X2", "anything"), ("Z9", "unknown")]
        rows, skipped = bench.build_queries(questions, rubrics, pairs)
        self.assertEqual([(r["set"], r["qtype"], r["lang"]) for r in rows],
                         [("orig", "identifier", "ko"), ("agent", "identifier", "en")])
        self.assertEqual(skipped, ["X2"])

    def test_agent_queries_come_from_case_three_and_four_streams(self):
        with tempfile.TemporaryDirectory() as tmp:
            for run_id, case in (("X1-c3-r1", "3"), ("X1-c1-r1", "1")):
                out = Path(tmp) / run_id / "out"
                out.mkdir(parents=True)
                (out / "record.json").write_text(json.dumps({"question_id": "X1", "case": case}))
                event = {"message": {"content": [
                    {"type": "tool_use", "name": "mcp__doclens__search_docs", "input": {"query": f"q{case}"}},
                    {"type": "tool_use", "name": "WebSearch", "input": {"query": "web"}},
                ]}}
                (out / "stream.jsonl").write_text(json.dumps(event) + "\n")
            self.assertEqual(bench.agent_queries([Path(tmp)]), [("X1", "q3")])


if __name__ == "__main__":
    unittest.main()
