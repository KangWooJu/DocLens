import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from judge import build_prompt, normalize, parse_verdict, scores  # noqa: E402

RUBRIC = {
    "question_id": "X01",
    "facts": [{"fact_id": "N1", "statement": "s", "basis": {"kind": "pack", "section_id": "sha256:aa"}}],
    "mandatory": [{"item_id": "M1", "fact_ids": ["N1"]}, {"item_id": "M2", "fact_ids": ["N1"]}],
    "conditional": [{"item_id": "C1", "fact_ids": ["N1"]}],
    "optional": [{"item_id": "O1", "fact_ids": ["N1"]}],
    "critical_errors": ["e"],
    "version_mixing_errors": ["v"],
    "notes": [],
}

CASE_3_ANSWER = """Spring Boot 4.1.2 공식 문서 Pack에서 확인했습니다. `server.port`를 설정합니다.

`search_docs` 결과(buildId `6cb5eb27-500b-4554-b199-0556ff483267`, publicationSequence 3)에 근거합니다.
모두 version 4.1.2, build `6cb5eb27-500b-4554-b199-0556ff483267`입니다.

| 1 | Web Server | https://docs.spring.io/spring-boot/4.1/how-to/webserver.html |

DocLens: 2/6 capped calls, 900/24000 capped estimatedTokens, 4 calls in total
"""

CASE_1_ANSWER = """WebFetch로 읽은 문서에 따르면 `server.port`를 설정합니다.

1. [Web Server](https://raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/x.adoc)

Web: 1 WebSearch calls, 2 WebFetch calls, 0 denied
"""


def verdict(**change):
    value = {
        "items": [
            {"item_id": "M1", "applies": True, "score": 2},
            {"item_id": "M2", "applies": True, "score": 1},
            {"item_id": "C1", "applies": False, "score": None},
        ],
        "citations": [
            {"claim": "a", "url": "u", "support": "supported", "version_unpinned": True},
            {"claim": "b", "url": "u", "support": "unsupported", "version_unpinned": False},
            {"claim": "c", "url": None, "support": "unverifiable", "version_unpinned": False},
        ],
        "version_mixing": [],
        "critical_errors": [{"description": "d", "evidence": "e", "false_citation": False}],
        "completion": "answered",
    }
    return value | change


class NormalizeTests(unittest.TestCase):
    def test_case_3_traces_are_removed_and_content_kept(self):
        text, removed = normalize(CASE_3_ANSWER)

        for trace in ["DocLens", "Pack", "search_docs", "6cb5eb27", "publicationSequence", "capped calls"]:
            self.assertNotIn(trace, text)
        for content in ["`server.port`를 설정합니다", "https://docs.spring.io/spring-boot/4.1/how-to/webserver.html"]:
            self.assertIn(content, text)
        kinds = {entry["kind"] for entry in removed}
        self.assertEqual(kinds, {"summary_line", "build_id", "publication_sequence", "tool_name", "product_name"})

    def test_case_1_traces_are_removed_and_content_kept(self):
        text, removed = normalize(CASE_1_ANSWER)

        self.assertNotIn("WebFetch", text)
        self.assertNotIn("Web:", text)
        self.assertIn("[source]로 읽은 문서에 따르면", text)
        self.assertIn("raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/x.adoc", text)
        summary = "Web: 1 WebSearch calls, 2 WebFetch calls, 0 denied"
        self.assertEqual(removed[0], {"kind": "summary_line", "text": summary})

    def test_ordinary_words_stay(self):
        text, removed = normalize("Use the packaging plugin, a Packet header and WebSearcher class.\n")

        self.assertEqual(removed, [])
        self.assertEqual(text, "Use the packaging plugin, a Packet header and WebSearcher class.\n")

    def test_prompt_holds_policy_rubric_question_and_answer_only(self):
        question = {"question_id": "X01", "user_input": "q?", "split": "s"}

        prompt = build_prompt({"policy_id": "p"}, question, RUBRIC, "A\n")

        self.assertIn('"policy_id": "p"', prompt)
        self.assertIn('"user_input": "q?"', prompt)
        self.assertIn('"item_id": "M1"', prompt)
        self.assertIn("<answer>\nA\n</answer>", prompt)
        self.assertNotIn('"split"', prompt)


class VerdictTests(unittest.TestCase):
    def test_reply_in_a_code_fence_parses_and_scores_are_computed(self):
        parsed = parse_verdict("```json\n" + json.dumps(verdict()) + "\n```", RUBRIC)

        result = scores(parsed)
        self.assertEqual(result["required_score"], 0.75)
        self.assertEqual(result["content_score"], 0.75)
        self.assertEqual(result["citation_support_ratio"], 0.5)
        self.assertAlmostEqual(result["unverifiable_ratio"], 1 / 3)
        self.assertEqual((result["version_unpinned"], result["critical_count"]), (1, 1))

    def test_applied_conditional_counts_in_content_score_only(self):
        items = verdict()["items"][:2] + [{"item_id": "C1", "applies": True, "score": 0}]

        result = scores(parse_verdict(json.dumps(verdict(items=items)), RUBRIC))

        self.assertEqual(result["required_score"], 0.75)
        self.assertEqual(result["content_score"], 0.5)

    def test_missing_item_bad_score_and_prose_are_rejected(self):
        for reply in [
            json.dumps(verdict(items=verdict()["items"][1:])),
            json.dumps(verdict(items=[{"item_id": "M1", "score": 3}] + verdict()["items"][1:])),
            json.dumps(verdict(completion="done")),
            "I cannot grade this.",
        ]:
            with self.subTest(reply=reply[:40]), self.assertRaises(ValueError):
                parse_verdict(reply, RUBRIC)


if __name__ == "__main__":
    unittest.main()
