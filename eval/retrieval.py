"""Case 3 and 4 retrieval diagnostic: did search_docs and get_document_section return the rubric facts' basis sections.

Usage: python3 eval/retrieval.py <runs-root> --rubrics <rubrics.jsonl>

Evaluator side only: reads the run's stream after the run and writes out/retrieval.json; nothing of it reaches
the answering agent. A fact counts when its basis is a Pack section (basis.kind "pack" with a section_id); it is
hit when a returned result has that sectionId.
"""

import argparse
import json
from pathlib import Path

from judge import load_jsonl
from summarize import read_events, result_text

RETRIEVAL_TOOLS = ("__search_docs", "__get_document_section")


def retrieval_calls(events):
    """Returned results per search_docs / get_document_section call of the main loop, in call order"""
    calls, by_id = [], {}
    for event in events:
        content = event.get("message", {}).get("content")
        if not isinstance(content, list):
            continue
        for block in content:
            if block.get("type") == "tool_use" and block["name"].endswith(RETRIEVAL_TOOLS):
                by_id[block["id"]] = {"call": len(calls) + 1, "tool": block["name"].split("__")[-1], "results": []}
                calls.append(by_id[block["id"]])
            elif block.get("type") == "tool_result" and block.get("tool_use_id") in by_id:
                call = by_id[block["tool_use_id"]]
                try:
                    results = json.loads(result_text(block.get("content"))).get("results") or []
                except (ValueError, AttributeError):
                    call["error"] = "tool result is not a JSON object"
                    continue
                for position, result in enumerate(results, start=1):
                    attributes = result.get("attributes") or {}
                    citation = result.get("citation") or {}
                    call["results"].append(
                        {
                            "rank": attributes.get("rank") or position,
                            "section_id": attributes.get("sectionId"),
                            "document_id": attributes.get("documentId"),
                            "url": citation.get("url"),
                            "heading_path": citation.get("headingPath"),
                        }
                    )
    return calls


def diagnose(events, rubric):
    calls = retrieval_calls(events)
    facts = [
        fact for fact in rubric["facts"] if fact["basis"].get("kind") == "pack" and fact["basis"].get("section_id")
    ]
    mandatory_ids = {fact_id for item in rubric.get("mandatory") or [] for fact_id in item["fact_ids"]}
    wanted = {fact["basis"]["section_id"] for fact in facts}
    report_facts = []
    for fact in facts:
        basis = fact["basis"]
        hits = [
            (call["call"], result["rank"])
            for call in calls
            for result in call["results"]
            if result["section_id"] == basis["section_id"]
        ]
        report_facts.append(
            {
                "fact_id": fact["fact_id"],
                "mandatory": fact["fact_id"] in mandatory_ids,
                "section_id": basis["section_id"],
                "heading_path": basis.get("heading_path"),
                "hit": bool(hits),
                "document_hit": any(r["document_id"] == basis.get("document_id") for c in calls for r in c["results"]),
                "first_hit": {"call": hits[0][0], "rank": hits[0][1]} if hits else None,
            }
        )
    for call in calls:
        ranks = [result["rank"] for result in call["results"] if result["section_id"] in wanted]
        call["first_hit_rank"] = min(ranks) if ranks else None
    mandatory = [fact for fact in report_facts if fact["mandatory"]]
    return {
        "question_id": rubric["question_id"],
        "pack_facts": len(report_facts),
        "hits": sum(fact["hit"] for fact in report_facts),
        "hit_ratio": sum(fact["hit"] for fact in report_facts) / len(report_facts) if report_facts else None,
        "mandatory_hit_ratio": sum(fact["hit"] for fact in mandatory) / len(mandatory) if mandatory else None,
        "null_reason": None if report_facts else "no fact with a Pack section basis",
        "facts": report_facts,
        "calls": calls,
    }


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("runs_root", type=Path)
    parser.add_argument("--rubrics", type=Path, required=True)
    args = parser.parse_args(argv)
    rubrics = load_jsonl(args.rubrics)
    for record_path in sorted(args.runs_root.glob("*/out/record.json")):
        record = json.loads(record_path.read_text())
        if record["case"] not in ("3", "4"):
            continue
        report = diagnose(read_events(record_path.with_name("stream.jsonl")), rubrics[record["question_id"]])
        record_path.with_name("retrieval.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
        print(f"{record['run_id']} hits {report['hits']}/{report['pack_facts']}", flush=True)


if __name__ == "__main__":
    main()
