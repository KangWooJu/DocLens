import json
import shutil
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import relations  # noqa: E402
from judge import parse_verdict, tiebreak_runs  # noqa: E402

PAIR = {"from": "3.5.16", "to": "4.1.2"}

# Synthetic rubric with names from the public tuning set only (graph-fixture-names.txt)
RUBRIC = {
    "question_id": "S01",
    "version_pair": PAIR,
    "mandatory": [{"item_id": "M1", "fact_ids": ["F1"]}],
    "conditional": [],
    "gold_relations": [
        {"kind": "RENAMED_TO", "from": "spring.data.mongodb.uri", "to": "spring.mongodb.uri", "version": "4.0.0"},
        {"kind": "NO_CHANGE", "from": "spring.session.jdbc.table-name", "to": None, "version": None},
        {"kind": "NO_CHANGE", "from": "spring.mongodb.*", "to": None, "version": None},
    ],
}

RENAMED = {"kind": "RENAMED_TO", "from": "spring.data.mongodb.uri", "to": "spring.mongodb.uri", "version": "4.0.0"}
REMOVED_TABLE = {"kind": "REMOVED_IN", "from": "spring.session.jdbc.table-name", "to": None, "version": "4.0.0"}


def reply(relation_list):
    """Judge reply text for one answer with the given relation list"""
    return json.dumps(
        {
            "items": [{"item_id": "M1", "applies": True, "score": 2, "reason": "r"}],
            "citations": [],
            "version_mixing": [],
            "critical_errors": [],
            "completion": "answered",
            "relations": relation_list,
        }
    )


class MergeTests(unittest.TestCase):
    def test_agreeing_passes_need_no_third_pass(self):
        first = [RENAMED]
        second = [dict(RENAMED, version="4.0", **{"from": "`Spring.Data.MongoDB.uri`"})]
        self.assertFalse(relations.needs_third_pass(first, second))
        self.assertEqual(relations.merge(first, second), [RENAMED])

    def test_third_pass_decides_each_disputed_relation(self):
        first = [RENAMED, REMOVED_TABLE]
        second = [RENAMED]
        self.assertTrue(relations.needs_third_pass(first, second))
        with self.assertRaises(ValueError):
            relations.merge(first, second)
        self.assertEqual(len(relations.merge(first, second, third=[RENAMED, REMOVED_TABLE])), 2)
        self.assertEqual(len(relations.merge(first, second, third=[])), 1)

    def test_schema_check(self):
        relations.check([RENAMED])
        for bad in ([{"kind": "CHANGED", "from": "a"}], [{"kind": "REMOVED_IN", "from": ""}], {"kind": "x"}):
            with self.assertRaises(ValueError):
                relations.check(bad)


class FalsePositiveTests(unittest.TestCase):
    def flags(self, relation_list):
        return relations.false_positives(relation_list, RUBRIC["gold_relations"], PAIR)

    def test_name_level_claims_inside_the_interval_count(self):
        self.assertEqual(self.flags([REMOVED_TABLE]), [REMOVED_TABLE])
        unversioned = dict(REMOVED_TABLE, kind="DEPRECATED_IN", version=None)
        self.assertEqual(self.flags([unversioned]), [unversioned])
        # Prefix gold name covers every name below it
        introduced = {"kind": "INTRODUCED_IN", "from": "spring.mongodb.uri", "to": None, "version": "4.0.0"}
        self.assertEqual(self.flags([introduced]), [introduced])

    def test_claims_outside_the_interval_or_about_changed_names_do_not_count(self):
        before = dict(REMOVED_TABLE, kind="DEPRECATED_IN", version="3.4.0")
        at_from = dict(REMOVED_TABLE, version="3.5.16")
        self.assertEqual(self.flags([before, at_from, RENAMED]), [])
        no_change = {"kind": "NO_CHANGE", "from": "spring.session.jdbc.table-name", "to": None, "version": None}
        self.assertEqual(self.flags([no_change]), [])

    def test_item_needs_more_than_half_of_its_runs(self):
        self.assertTrue(relations.item_false_positive([1, 1, 1, 0, 0]))
        self.assertFalse(relations.item_false_positive([1, 1, 0, 0, 0]))
        self.assertTrue(relations.item_false_positive([1, 1, 0]))
        self.assertFalse(relations.item_false_positive([]))


class EndToEndTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)

    def write_run(self, run_id, passes):
        out = self.root / run_id / "out"
        out.mkdir(parents=True)
        for file_name, relation_list in passes.items():
            verdict = parse_verdict(reply(relation_list), RUBRIC)
            result = {"run_id": run_id, "question_id": "S01", "status": "ok", **verdict}
            (out / file_name).write_text(json.dumps(result))
        return out

    def test_judge_relation_lists_to_item_false_positive(self):
        """Five synthetic runs of one item: three claim a removal of a NO_CHANGE name after the merge"""
        runs = {
            "r1": {"judge-1.json": [REMOVED_TABLE], "judge-2.json": [REMOVED_TABLE]},
            "r2": {"judge-1.json": [REMOVED_TABLE, RENAMED], "judge-2.json": [REMOVED_TABLE, RENAMED]},
            "r3": {"judge-1.json": [REMOVED_TABLE], "judge-2.json": [], "tiebreak-3.json": [REMOVED_TABLE]},
            "r4": {"judge-1.json": [REMOVED_TABLE], "judge-2.json": [], "tiebreak-3.json": []},
            "r5": {"judge-1.json": [RENAMED], "judge-2.json": [RENAMED]},
        }
        outs = {run_id: self.write_run(run_id, passes) for run_id, passes in runs.items()}
        merged = {run_id: relations.merged_from(out) for run_id, out in outs.items()}
        flags = [bool(relations.false_positives(merged[r], RUBRIC["gold_relations"], PAIR)) for r in sorted(merged)]
        self.assertEqual(flags, [True, True, True, False, False])
        self.assertTrue(relations.item_false_positive(flags))

    def test_disagreement_waits_for_the_third_pass(self):
        out = self.write_run("r1", {"judge-1.json": [REMOVED_TABLE], "judge-2.json": []})
        self.assertIsNone(relations.merged_from(out))
        self.assertEqual(tiebreak_runs([out.parent], {"S01": RUBRIC}), [out.parent])
        agreed = self.write_run("r2", {"judge-1.json": [RENAMED], "judge-2.json": [RENAMED]})
        self.assertEqual(tiebreak_runs([agreed.parent], {"S01": RUBRIC}), [])


class PrecisionRecallTests(unittest.TestCase):
    def test_micro_counts_over_labeled_answers(self):
        predicted = {"a": [RENAMED, REMOVED_TABLE], "b": [], "unlabeled": [RENAMED]}
        labeled = {"a": [RENAMED], "b": [RENAMED]}
        result = relations.precision_recall(predicted, labeled)
        self.assertEqual((result["true_positives"], result["false_positives"], result["false_negatives"]), (1, 1, 1))
        self.assertEqual((result["precision"], result["recall"]), (0.5, 0.5))
        self.assertIsNone(relations.precision_recall({}, {})["precision"])


if __name__ == "__main__":
    unittest.main()
