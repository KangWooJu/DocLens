import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from retrieval import diagnose  # noqa: E402


def hit(rank, section, document="sha256:doc-a"):
    return {
        "kind": "CHUNK",
        "citation": {"url": f"https://docs.example/{section}", "headingPath": ["H", section]},
        "attributes": {"sectionId": section, "documentId": document, "parentSectionId": None, "rank": rank},
    }


def call(call_id, name, results):
    use = {"type": "assistant", "message": {"content": [{"type": "tool_use", "id": call_id, "name": name}]}}
    body = json.dumps({"status": "OK", "results": results})
    block = {"type": "tool_result", "tool_use_id": call_id, "content": body}
    result = {"type": "user", "message": {"content": [block]}}
    return [use, result]


EVENTS = (
    call("g", "mcp__doclens__get_status", [{"kind": "STATUS", "attributes": {"readiness": "READY"}}])
    + call("s1", "mcp__doclens__search_docs", [hit(1, "sec-x"), hit(2, "sec-b")])
    + call("s2", "mcp__doclens__get_document_section", [{**hit(None, "sec-a"), "kind": "SECTION"}])
)

RUBRIC = {
    "question_id": "X01",
    "facts": [
        {"fact_id": "N1", "basis": {"kind": "pack", "section_id": "sec-a", "document_id": "sha256:doc-a"}},
        {"fact_id": "N2", "basis": {"kind": "pack", "section_id": "sec-b", "document_id": "sha256:doc-a"}},
        {"fact_id": "N3", "basis": {"kind": "pack", "section_id": "sec-c", "document_id": "sha256:doc-c"}},
        {"fact_id": "N4", "basis": {"kind": "external_official", "section_id": None}},
    ],
    "mandatory": [{"item_id": "M1", "fact_ids": ["N1", "N3"]}],
}


class RetrievalTests(unittest.TestCase):
    def test_hits_ratio_and_first_hit_rank(self):
        report = diagnose(EVENTS, RUBRIC)

        self.assertEqual((report["pack_facts"], report["hits"]), (3, 2))
        self.assertAlmostEqual(report["hit_ratio"], 2 / 3)
        self.assertEqual(report["mandatory_hit_ratio"], 0.5)
        facts = {fact["fact_id"]: fact for fact in report["facts"]}
        self.assertEqual(facts["N1"]["first_hit"], {"call": 2, "rank": 1})
        self.assertEqual(facts["N2"]["first_hit"], {"call": 1, "rank": 2})
        self.assertFalse(facts["N3"]["hit"])
        self.assertFalse(facts["N3"]["document_hit"])
        self.assertEqual([(c["tool"], c["first_hit_rank"]) for c in report["calls"]], [
            ("search_docs", 2),
            ("get_document_section", 1),
        ])

    def test_event_with_a_string_message_is_skipped(self):
        refused = {"type": "system", "subtype": "permission_denied", "message": "Permission to use Glob has been denied."}

        self.assertEqual(diagnose([refused, *EVENTS], RUBRIC), diagnose(EVENTS, RUBRIC))

    def test_no_pack_fact_gives_null_with_reason(self):
        report = diagnose(EVENTS, {"question_id": "X02", "facts": RUBRIC["facts"][3:], "mandatory": []})

        self.assertIsNone(report["hit_ratio"])
        self.assertEqual(report["null_reason"], "no fact with a Pack section basis")


if __name__ == "__main__":
    unittest.main()
