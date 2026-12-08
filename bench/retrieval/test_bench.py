"""Checks of the retrieval bench metrics, qrels and query set; synthetic data only, no server"""

import argparse
import json
import sqlite3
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
        self.assertEqual(bench.hit(ranked, {"a": 2}, 5), 0.0)
        self.assertEqual(bench.ndcg(ranked, grades, 10), 0.0)

    def test_hit_needs_a_grade_two_section_in_the_top_k(self):
        self.assertEqual(bench.hit(["a", "b"], {"a": 1, "b": 2}, 5), 1.0)
        self.assertEqual(bench.hit(["a"], {"a": 1}, 5), 0.0)

    def test_query_metrics_use_deduplicated_sections(self):
        metrics = bench.query_metrics(["x", "x", "a"], {"a": 1})
        self.assertEqual(metrics["mrr@10"], 0.5)

    def test_bootstrap_ci_brackets_the_mean_and_is_seeded(self):
        values = [0.0, 1.0] * 20
        low, high = bench.bootstrap_ci(values, 7, resamples=2000)
        self.assertLess(low, 0.5)
        self.assertGreater(high, 0.5)
        self.assertEqual(bench.bootstrap_ci(values, 7, resamples=2000), [low, high])

    def test_one_sided_lower_bound_sits_below_the_two_sided_interval_low(self):
        values = [0.0, 1.0] * 20
        low, _ = bench.bootstrap_ci(values, 7, resamples=2000)
        self.assertGreater(bench.lower_bound(values, 7, resamples=2000), low)
        self.assertLess(bench.lower_bound(values, 7, resamples=2000), 0.5)

    def test_percentile_is_nearest_rank(self):
        self.assertEqual(bench.percentile(list(range(1, 101)), 0.95), 95)
        self.assertEqual(bench.percentile([5.0], 0.5), 5.0)


class CompareTests(unittest.TestCase):
    def test_randomization_test_separates_a_clear_shift_from_noise(self):
        self.assertLess(bench.paired_test([0.2] * 30, 1, permutations=2000), 0.01)
        self.assertGreater(bench.paired_test([0.1, -0.1] * 15, 1, permutations=2000), 0.5)

    @staticmethod
    def fake_run(values):
        """Synthetic run: key -> (question_id, set, value); en and agent rows are English"""
        return {"queries": [
            {"key": k, "question_id": qid, "set": s, "qtype": "other", "lang": "ko" if s == "orig" else "en",
             "category": "A", "metrics": {"ndcg@10": v}}
            for k, (qid, s, v) in values.items()
        ]}

    def test_compare_pairs_queries_by_key_and_counts_questions(self):
        base = self.fake_run({"q1": ("X1", "orig", 0.2), "q2": ("X2", "orig", 0.5)})
        other = self.fake_run({"q1": ("X1", "orig", 0.4), "q2": ("X2", "orig", 0.5), "q3": ("X3", "orig", 1.0)})
        result = bench.compare(base, other, "ndcg@10", 1)
        self.assertEqual(result["all"]["questions"], 2)
        self.assertAlmostEqual(result["all"]["mean_difference"], 0.1)
        self.assertEqual((result["all"]["better"], result["all"]["worse"]), (1, 0))

    def test_compare_averages_within_a_question_before_testing(self):
        base = self.fake_run({"a1": ("X1", "agent", 0.0), "a2": ("X1", "agent", 0.0), "a3": ("X2", "agent", 0.0)})
        other = self.fake_run({"a1": ("X1", "agent", 1.0), "a2": ("X1", "agent", 0.0), "a3": ("X2", "agent", 0.2)})
        result = bench.compare(base, other, "ndcg@10", 1)
        self.assertEqual(result["agent"]["questions"], 2)
        self.assertAlmostEqual(result["agent"]["mean_difference"], (0.5 + 0.2) / 2)

    def test_ko_en_effect_is_the_per_question_difference_of_differences(self):
        base = self.fake_run({"k": ("X1", "orig", 0.1), "e": ("X1", "en", 0.5)})
        other = self.fake_run({"k": ("X1", "orig", 0.6), "e": ("X1", "en", 0.6)})
        result = bench.compare(base, other, "ndcg@10", 1)
        self.assertAlmostEqual(result["ko-en effect"]["mean_difference"], 0.5 - 0.1)

    def test_question_means_weigh_each_question_once(self):
        rows = [{"question_id": "X1", "set": "agent", "metrics": {"m": 1.0}}] * 3 + [
            {"question_id": "X2", "set": "agent", "metrics": {"m": 0.0}}]
        self.assertEqual(sorted(bench.question_means(rows, "m")), [0.0, 1.0])

    def test_lang_en_weighs_the_q_en_query_and_the_agent_block_equally(self):
        base = self.fake_run({"e": ("X1", "en", 0.0), "a1": ("X1", "agent", 0.0), "a2": ("X1", "agent", 0.0),
                              "a3": ("X1", "agent", 0.0), "k": ("X1", "orig", 0.0)})
        other = self.fake_run({"e": ("X1", "en", 0.4), "a1": ("X1", "agent", 1.0), "a2": ("X1", "agent", 0.0),
                               "a3": ("X1", "agent", 0.2), "k": ("X1", "orig", 0.9)})
        result = bench.compare(base, other, "ndcg@10", 1)
        self.assertAlmostEqual(result["lang/en"]["mean_difference"], (0.4 + 0.4) / 2)
        self.assertNotIn("orig", {r["set"] for r in other["queries"] if "lang/en" in bench.group_names(r)})


class SplitTests(unittest.TestCase):
    def test_identifier_candidates_follow_the_server_rule(self):
        self.assertEqual(bench.identifier_candidates("  server.port 설정 "), {"server.port 설정", "server.port", "설정"})
        self.assertEqual(bench.identifier_candidates("   "), set())

    def test_identifier_candidates_match_the_java_converter_tests(self):
        # cases from SearchTermsConverterTests
        self.assertEqual(bench.identifier_candidates('NEAR(a "b c* -d'), {'NEAR(a "b c* -d', "NEAR(a", '"b', "c*", "-d"})
        self.assertEqual(bench.identifier_candidates(" @@ ( "), {"@@ (", "@@", "("})
        # Java strip() keeps a no-break space and \\s+ splits only on ASCII whitespace
        self.assertEqual(bench.identifier_candidates("\u3000a\u00a0b c\u2003"), {"a\u00a0b c", "a\u00a0b", "c"})

    def test_rows_get_split_and_identifier_flag_from_the_pack(self):
        rows = [{"question_id": "T01", "query": "server.port 바꾸기"}, {"question_id": "F02", "query": "포트 바꾸기"}]
        tagged = bench.split_rows(rows, {"server.port"})
        self.assertEqual([(r["split"], r["identifier"]) for r in tagged], [("T", True), ("F", False)])

    def test_pack_identifiers_are_read_from_the_identifiers_table(self):
        with tempfile.TemporaryDirectory() as tmp:
            pack = Path(tmp) / "x.pack"
            with sqlite3.connect(pack) as connection:
                connection.execute("CREATE TABLE identifiers (identifier TEXT, chunk_rowid INTEGER)")
                connection.executemany("INSERT INTO identifiers VALUES (?, ?)", [("a.b", 1), ("a.b", 2), ("C", 3)])
            self.assertEqual(bench.pack_identifiers(pack), {"a.b", "C"})

    def test_select_rows_refuses_mixed_files_and_sealed_final_rows(self):
        select = [{"question_id": "T01"}, {"question_id": "D02"}]
        final = [{"question_id": "F01"}]
        self.assertEqual(len(bench.select_rows(select, ["T", "D"], False)), 2)
        self.assertEqual(len(bench.select_rows(select, ["D"], False)), 1)
        with self.assertRaises(SystemExit):
            bench.select_rows(select + final, ["T", "D", "F"], True)
        with self.assertRaises(SystemExit):
            bench.select_rows(final, ["F"], False)
        self.assertEqual(len(bench.select_rows(final, ["F"], True)), 1)


class RankIdentityTests(unittest.TestCase):
    def test_rank_identity_allows_a_shorter_list_only_when_it_was_truncated(self):
        def run(rankings):
            return {"queries": [{"key": k, "result": {"chunks": v, "truncated": t}} for k, (v, t) in rankings.items()]}

        base = run({"cut": (["a", "b", "c"], False), "short": (["a", "b", "c"], False), "order": (["a", "b"], False),
                    "only-base": (["x"], False)})
        other = run({"cut": (["a", "b"], True), "short": (["a", "b"], False), "order": (["b", "a"], False),
                     "only-other": (["y"], False)})
        self.assertEqual(bench.rank_identity(base, other),
                         {"queries": 3, "mismatches": 2, "mismatched_keys": ["order", "short"]})


class StatusTests(unittest.TestCase):
    @staticmethod
    def args(**kwargs):
        defaults = {"expect_build": "b1", "expect_mode": "bm25", "expect_model_key": None, "expect_pack_sha": None,
                    "require_retrieval": False, "cache": "."}
        return argparse.Namespace(**{**defaults, **kwargs})

    def test_v040_status_vouches_only_for_bm25(self):
        status = {"installedBuilds": [{"buildId": "b1"}]}
        bench.check_status(status, self.args())
        with self.assertRaises(RuntimeError):
            bench.check_status(status, self.args(expect_mode="hybrid"))
        with self.assertRaises(RuntimeError):
            bench.check_status(status, self.args(expect_model_key="m1"))

    def test_search_status_must_report_the_expected_mode_and_model_for_the_build(self):
        status = {"installedBuilds": [{"buildId": "b1"}],
                  "search": {"modeRequested": "hybrid", "modelKey": "m1",
                             "packs": [{"buildId": "b1", "modeEffective": "hybrid", "modelKey": "m1"}]}}
        bench.check_status(status, self.args(expect_mode="hybrid", expect_model_key="m1"))
        with self.assertRaises(RuntimeError):
            bench.check_status(status, self.args(expect_mode="bm25"))
        with self.assertRaises(RuntimeError):
            bench.check_status(status, self.args(expect_mode="hybrid", expect_model_key="m2"))

    def test_pack_sha_must_match_every_pack_in_the_cache(self):
        with tempfile.TemporaryDirectory() as cache:
            pack = Path(cache, "packs", "p", "b1", "x.pack")
            pack.parent.mkdir(parents=True)
            pack.write_bytes(b"pack")
            good = bench.hashlib.sha256(b"pack").hexdigest()
            bench.check_status({"installedBuilds": [{"buildId": "b1"}]}, self.args(cache=cache, expect_pack_sha=good))
            with self.assertRaises(RuntimeError):
                bench.check_status({"installedBuilds": [{"buildId": "b1"}]}, self.args(cache=cache, expect_pack_sha="0"))

    def test_missing_retrieval_object_is_unknown_and_fails_only_when_required(self):
        class FakeServer:
            def tool(self, name, arguments):
                return {"structuredContent": {"results": [], "resolved": {"buildId": "b1"}}}, 1.0

        args = self.args(expect_mode="hybrid", project="p", version="v", top_k=5, max_context_tokens=10)
        outcome, _ = bench.search(FakeServer(), "q", args, {})
        self.assertEqual(outcome["used"], "unknown")
        with self.assertRaises(RuntimeError):
            bench.search(FakeServer(), "q", self.args(require_retrieval=True, project="p", version="v", top_k=5,
                                                      max_context_tokens=10), {})


class EnglishRowsTests(unittest.TestCase):
    def test_english_rows_copy_the_orig_row_with_the_translation(self):
        rows = [{"key": "orig:T01:x", "set": "orig", "question_id": "T01", "lang": "ko", "query": "포트 바꾸기",
                 "qrels": {"s": 2}, "split": "T", "identifier": False},
                {"key": "agent:T01:y", "set": "agent", "question_id": "T01", "lang": "en", "query": "port"}]
        out = bench.english_rows(rows, [{"question_id": "T01", "query": "change server.port"}], {"server.port"})
        self.assertEqual(len(out), 1)
        self.assertEqual((out[0]["set"], out[0]["lang"], out[0]["qrels"], out[0]["identifier"]), ("en", "en", {"s": 2}, True))
        self.assertTrue(out[0]["key"].startswith("en:T01:"))
        with self.assertRaises(SystemExit):
            bench.english_rows(rows, [], set())
        with self.assertRaises(SystemExit):
            bench.english_rows(rows, [{"question_id": "T01", "query": "포트"}], set())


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


def make_pack(path, sections):
    """Pack with sections and chunks tables only: section id -> (document id, text)"""
    with sqlite3.connect(path) as connection:
        connection.execute("CREATE TABLE sections (section_id TEXT, document_id TEXT, heading_path TEXT)")
        connection.execute("CREATE TABLE chunks (section_id TEXT, ordinal INTEGER, content TEXT)")
        for sid, (doc, text) in sections.items():
            connection.execute("INSERT INTO sections VALUES (?, ?, ?)", (sid, doc, json.dumps([doc, sid])))
            if text:
                connection.execute("INSERT INTO chunks VALUES (?, 0, ?)", (sid, text))
    connection.close()


def run_report(rows):
    return {"seed": 1, "label": "synthetic", "latency_ms": {"p50": 1.0, "p95": 1.0, "n": 1}, "heap_used_kb": {},
            "rss_max_kb": 0, "queries_files": {"q.jsonl": "abc"},
            "queries": [{"key": f"{s}:{q}:{i}", "set": s, "question_id": q, "category": "A", "qtype": "other",
                         "lang": "ko", "qrels": grades, "result": {"sections": ranked}, "metrics": {}}
                        for i, (s, q, grades, ranked) in enumerate(rows)]}


POOL_SECTIONS = {
    "a1": ("docA", "alpha one"), "a2": ("docA", "alpha two, a hybrid vector retrieval note"), "a3": ("docA", "alpha three"),
    "b1": ("docB", "beta one"), "b2": ("docB", "beta two"), "b3": ("docB", "beta three"), "b4": ("docB", ""),
    "c1": ("docC", "gamma one"),
}
POOL_RUBRICS = [
    {"question_id": "Q1", "user_input": "질문 하나", "facts": [{"fact_id": "N1", "statement": "fact one"},
                                                       {"fact_id": "N2", "statement": "fact two"}],
     "mandatory": [{"item_id": "M1", "criterion": "c", "fact_ids": ["N1"]}]},
    {"question_id": "Q2", "user_input": "질문 둘", "facts": [],
     "mandatory": [{"item_id": "M1", "criterion": "needs beta", "fact_ids": []}]},
]
QRELS = {"Q1": {"a1": 2}, "Q2": {"b1": 2}}


class PoolTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.pack = self.root / "p.pack"
        make_pack(self.pack, POOL_SECTIONS)
        self.rubrics = self.root / "rubrics.jsonl"
        self.rubrics.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in POOL_RUBRICS))
        runs = {
            "bm25": [("orig", "Q1", QRELS["Q1"], ["a1", "c1", "c1"]), ("en", "Q1", QRELS["Q1"], ["a2"]),
                     ("orig", "Q2", QRELS["Q2"], ["b2"])],
            "hybrid": [("orig", "Q1", QRELS["Q1"], ["c1", "a2"]), ("orig", "Q2", QRELS["Q2"], ["b1", "b2", "c1"])],
        }
        self.runs = []
        for name, rows in runs.items():
            (self.root / name).mkdir()
            (self.root / name / "results.json").write_text(json.dumps(run_report(rows)))
            self.runs.append(self.root / name)

    def tearDown(self):
        self.tmp.cleanup()

    def args(self, **extra):
        return argparse.Namespace(runs=self.runs, rubrics=[self.rubrics], pack=self.pack, seed=7, batch_size=2,
                                  model="fake", attempts=2, out=self.root / "pool", **extra)

    def test_pool_holds_unjudged_top_sections_once_per_question_across_runs(self):
        runs = [(str(d), json.loads((d / "results.json").read_text())) for d in self.runs]
        qrels_by_q, top, pairs, rates = bench.collect_pool(runs)
        self.assertEqual(pairs, [("Q1", "a2"), ("Q1", "c1"), ("Q2", "b2"), ("Q2", "c1")])
        self.assertEqual(qrels_by_q, QRELS)
        self.assertEqual(rates[str(self.runs[0])], 3 / 4)

    def test_controls_are_grade_two_pairs_and_other_question_documents_outside_every_top_list(self):
        sections = bench.pack_sections(self.pack)
        top = {"Q1": {"a1", "a2", "c1"}, "Q2": {"a2", "b1", "b2", "c1"}}
        positives, negatives = bench.pool_controls(QRELS, top, sections, 7)
        self.assertEqual(positives, [("Q1", "a1"), ("Q2", "b1")])
        self.assertEqual(len(negatives), 2)
        # Q1 draws only from docB (b4 has no text), Q2 only from docA outside its top list (a2)
        self.assertIn(negatives[0], [("Q1", "b1"), ("Q1", "b2"), ("Q1", "b3")])
        self.assertIn(negatives[1], [("Q2", "a1"), ("Q2", "a3")])
        self.assertEqual(bench.pool_controls(QRELS, top, sections, 7), (positives, negatives))

    def test_batches_keep_one_question_and_the_size_limit_and_follow_the_seed(self):
        items = [{"question_id": q, "section_id": str(i)} for q, n in (("Q1", 5), ("Q2", 2)) for i in range(n)]
        batches = bench.pool_batches(items, 2, 1)
        self.assertEqual(sorted(len(b) for b in batches), [1, 2, 2, 2])
        self.assertTrue(all(len({i["question_id"] for i in b}) == 1 for b in batches))
        self.assertEqual(sorted((i["question_id"], i["section_id"]) for b in batches for i in b),
                         sorted((i["question_id"], i["section_id"]) for i in items))
        self.assertNotEqual(bench.pool_batches(items, 2, 1), bench.pool_batches(items, 2, 2))

    def test_prompt_hides_mode_words_and_flags_mandatory_facts(self):
        sections = bench.pack_sections(self.pack)
        prompt = bench.pool_prompt(POOL_RUBRICS[0], [{"section_id": "a2"}], sections, bench.pool_normalization())
        self.assertIn("[mandatory] fact one", prompt)
        self.assertIn("[not mandatory] fact two", prompt)
        self.assertNotRegex(prompt.lower(), "hybrid|vector|retrieval|bm25")
        self.assertIn("[term]", prompt)
        prompt = bench.pool_prompt(POOL_RUBRICS[1], [{"section_id": "b1"}], sections, [])
        self.assertIn("[mandatory] needs beta", prompt)
        self.assertEqual(bench.normalize_text("VectorStore and vector", [bench.MODE_TERMS]), ("VectorStore and [term]", 1))

    def test_grades_parse_only_complete_replies(self):
        self.assertEqual(bench.parse_grades('x {"grades": [{"item": 2, "grade": 0}, {"item": 1, "grade": 2}]}', 2), [2, 0])
        for reply in ('{"grades": [{"item": 1, "grade": 2}]}', '{"grades": [{"item": 1, "grade": 3}, {"item": 2, "grade": 0}]}',
                      'no json', '{"grades": [{"item": "1", "grade": 1}, {"item": 2, "grade": 0}]}'):
            with self.assertRaises(ValueError):
                bench.parse_grades(reply, 2)

    def test_majority_and_kappa(self):
        self.assertEqual(bench.majority([1, 1]), 1)
        self.assertEqual(bench.majority([0, 2, 2]), 2)
        self.assertEqual(bench.majority([0, 2, 1]), 1)
        self.assertEqual(bench.cohen_kappa([0, 1, 2], [0, 1, 2]), 1.0)
        self.assertAlmostEqual(bench.cohen_kappa([0, 0, 1, 1], [0, 1, 0, 1]), 0.0)

    def fake_judge(self, grade_of, calls):
        """Grades from grade_of(question, section, call label); never a real claude call"""
        sections = bench.pack_sections(self.pack)
        texts = {s["text"]: sid for sid, s in sections.items() if s["text"]}

        def call(prompt, label):
            calls.append(label)
            qid = "Q1" if "질문 하나" in prompt else "Q2"
            found = [texts[line] for line in prompt.replace("[term] [term] [term]", "hybrid vector retrieval").splitlines()
                     if line in texts]
            return json.dumps({"grades": [{"item": n, "grade": grade_of(qid, sid, label)} for n, sid in enumerate(found, 1)]}), {}, None
        return call

    def test_two_passes_third_on_disagreement_pooled_qrels_and_calibration(self):
        args = self.args()
        plan = bench.pool_plan(args)
        calls = []

        def grade_of(qid, sid, label):
            if (qid, sid) in (("Q1", "a1"), ("Q2", "b1")):
                return 2
            if sid == "c1":
                return {"pass-1": 1, "pass-2": 0, "pass-3": 1}[label.split("-b")[0]]
            return 0

        report = bench.run_pool(args, plan, self.fake_judge(grade_of, calls), bench.pool_normalization())
        self.assertEqual(report["counts"]["disagreed"], 2)
        self.assertTrue(all(label.startswith("pass-3") for label in calls[-report["counts"]["calls"]["pass-3"]:]))
        pooled = {r["question_id"]: r["qrels"] for r in bench.load_jsonl(args.out / "pooled-qrels.jsonl")}
        self.assertEqual(pooled, {"Q1": {"a1": 2, "c1": 1}, "Q2": {"b1": 2, "c1": 1}})
        self.assertTrue(report["calibration"]["passed"])
        self.assertEqual(report["decision_qrels"], "pooled")
        # a rerun reuses every saved batch reply
        before = len(calls)
        bench.run_pool(args, plan, self.fake_judge(grade_of, calls), bench.pool_normalization())
        self.assertEqual(len(calls), before)

    def test_failed_calibration_keeps_the_original_qrels_for_decisions(self):
        args = self.args()
        report = bench.run_pool(args, bench.pool_plan(args), self.fake_judge(lambda qid, sid, label: 1, []), [])
        self.assertEqual(report["calibration"]["negative_relevant_rate"], 1.0)
        self.assertFalse(report["calibration"]["passed"])
        self.assertEqual(report["decision_qrels"], "original")

    def test_unreadable_replies_stop_the_pass_after_the_attempts(self):
        args = self.args()
        calls = []

        def call(prompt, label):
            calls.append(label)
            return "not json", {}, None

        with self.assertRaises(SystemExit):
            bench.run_pool(args, bench.pool_plan(args), call, [])
        self.assertEqual(len(calls), 2)

    def test_dry_run_counts(self):
        estimate = bench.pool_estimate(bench.pool_plan(self.args()), self.args(), [])
        self.assertEqual((estimate["pairs"], estimate["positives"], estimate["negatives"], estimate["items"]), (4, 2, 2, 8))
        self.assertEqual(estimate["batches_per_pass"], [4, 4])
        self.assertGreater(estimate["input_tokens_two_passes"], 0)

    def test_rescore_uses_the_new_qrels_and_keeps_rankings_and_query_files(self):
        report = json.loads((self.runs[1] / "results.json").read_text())
        qrels_path = self.root / "q.jsonl"
        qrels_path.write_text(json.dumps({"question_id": "Q1", "qrels": {"c1": 2}}) + "\n"
                              + json.dumps({"question_id": "Q2", "qrels": {"b1": 2}}) + "\n")
        out = bench.rescore(report, {r["question_id"]: r["qrels"] for r in bench.load_jsonl(qrels_path)}, qrels_path)
        self.assertEqual(out["queries"][0]["metrics"]["mrr@10"], 1.0)
        self.assertEqual(out["queries"][0]["result"], report["queries"][0]["result"])
        self.assertEqual(out["queries_files"], report["queries_files"])
        self.assertEqual(report["queries"][0]["qrels"], QRELS["Q1"])
        with self.assertRaises(SystemExit):
            bench.rescore(report, {"Q1": {}}, qrels_path)


if __name__ == "__main__":
    unittest.main()
