import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from judge import build_prompt, check_rubric, normalize, parse_verdict  # noqa: E402
from test_judge import RUBRIC, verdict  # noqa: E402


class JudgePhaseSixTests(unittest.TestCase):
    RELATION_RUBRIC = RUBRIC | {"gold_relations": [{"kind": "NO_CHANGE", "from": "spring.session.jdbc.table-name", "to": None}]}

    def test_layer_phrases_go_and_the_facts_stay(self):
        answer = (
            "두 버전 metadata에서 변화 없음: `spring.session.jdbc.table-name`.\n"
            "두 버전 metadata 비교 결과, 기본값이 바뀌었습니다.\n"
            "이 관계는 확인 필요입니다.\n"
        )
        text, removed = normalize(answer)
        self.assertEqual(text, "변화 없음: `spring.session.jdbc.table-name`.\n기본값이 바뀌었습니다.\n이 관계는 확인 필요입니다.\n")
        self.assertEqual([item["kind"] for item in removed], ["layer_phrase", "layer_phrase"])

    def test_prompt_carries_version_pair_and_gold_relations(self):
        question = {"question_id": "X01", "user_input": "q", "version_pair": {"from": "3.5.16", "to": "4.1.2"}}
        prompt = build_prompt({}, question, self.RELATION_RUBRIC, "a\n")
        self.assertIn('"version_pair"', prompt)
        self.assertIn('"gold_relations"', prompt)
        self.assertIn('"relations"', prompt)

    def test_relation_list_is_required_and_checked_for_phase_six_rubrics(self):
        reply = verdict(completion="answered")
        with self.assertRaisesRegex(ValueError, "relations missing"):
            parse_verdict(json.dumps(reply), self.RELATION_RUBRIC)
        with self.assertRaisesRegex(ValueError, "relation kind"):
            parse_verdict(json.dumps(reply | {"relations": [{"kind": "MOVED", "from": "a"}]}), self.RELATION_RUBRIC)
        good = [{"kind": "REMOVED_IN", "from": "spring.session.jdbc.table-name", "to": None, "version": "4.0.0"}]
        parsed = parse_verdict(json.dumps(reply | {"relations": good}), self.RELATION_RUBRIC)
        self.assertEqual(parsed["relations"], good)
        # Older rubrics without gold relations stay as they were
        parse_verdict(json.dumps(reply), RUBRIC)

    def test_unknown_basis_or_relation_kind_is_rejected(self):
        for kind in ("config_metadata", "wiki", "spring_boot_source", "config_metadata_absence"):
            check_rubric(RUBRIC | {"facts": [{"fact_id": "F1", "basis": {"kind": kind}}]})
        with self.assertRaisesRegex(ValueError, "basis kind"):
            check_rubric(RUBRIC | {"facts": [{"fact_id": "F1", "basis": {"kind": "blog"}}]})
        with self.assertRaisesRegex(ValueError, "gold relation kind"):
            check_rubric(RUBRIC | {"gold_relations": [{"kind": "MOVED", "from": "a"}]})


if __name__ == "__main__":
    unittest.main()
