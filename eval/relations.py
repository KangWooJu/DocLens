"""Predicted relation lists of the Phase 6 judge: pass merge, H3 false positives, precision and recall.

A relation is {"kind", "from", "to", "version"}. Names compare in lower case without backticks, versions without
trailing zero parts ("4.0" equals "4.0.0").
"""

import json
import re
from pathlib import Path

KINDS = ("RENAMED_TO", "REPLACED_BY", "REMOVED_IN", "DEPRECATED_IN", "INTRODUCED_IN", "NO_CHANGE")

# Name-level relations an answer must not claim inside the interval for a gold NO_CHANGE name
NAME_LEVEL = {"RENAMED_TO", "REPLACED_BY", "REMOVED_IN", "DEPRECATED_IN", "INTRODUCED_IN"}


def name(value):
    return value.strip().strip("`").strip().lower() if value else None


def version(value):
    """Version as a tuple without trailing zero parts, None when it is missing or not numeric"""
    if not value:
        return None
    parts = [re.match(r"\d+", part) for part in str(value).strip().lstrip("v").split(".")]
    if not all(parts):
        return None
    numbers = [int(part.group()) for part in parts]
    while len(numbers) > 1 and numbers[-1] == 0:
        numbers.pop()
    return tuple(numbers)


def key(relation):
    raw = relation.get("version")
    return (
        relation["kind"],
        name(relation.get("from")),
        name(relation.get("to")),
        version(raw) or (str(raw).strip().lower() if raw else None),
    )


def check(relations):
    """Raises ValueError for a relation list that does not fit the schema"""
    if not isinstance(relations, list):
        raise ValueError("relations is not a list")
    for item in relations:
        if not isinstance(item, dict) or item.get("kind") not in KINDS:
            raise ValueError(f"relation kind {item.get('kind') if isinstance(item, dict) else item!r}")
        if not isinstance(item.get("from"), str) or not item["from"].strip():
            raise ValueError(f"relation {item['kind']} without a from name")
        for field in ("to", "version"):
            if item.get(field) is not None and not isinstance(item[field], str):
                raise ValueError(f"relation {item['kind']} {field} {item[field]!r}")


def needs_third_pass(first, second):
    return {key(r) for r in first} != {key(r) for r in second}


def merge(first, second, third=None):
    """Relations both passes list, plus those of one pass that the third pass also lists (2 of 3)"""
    a, b = {key(r) for r in first}, {key(r) for r in second}
    if a != b and third is None:
        raise ValueError("passes disagree on the relation list and there is no third pass")
    c = {key(r) for r in third or []}
    first_seen = {}
    for item in [*first, *second, *(third or [])]:
        first_seen.setdefault(key(item), item)
    return [first_seen[k] for k in sorted((a & b) | ((a ^ b) & c), key=str)]


def in_interval(value, pair):
    """True for a version inside (from, to]; a relation without a version claims the interval"""
    claimed = version(value)
    if claimed is None:
        return value is None or not str(value).strip()
    return version(pair["from"]) < claimed <= version(pair["to"])


def covers(gold_name, predicted_name):
    """Gold names may end in .* for a whole prefix"""
    if gold_name.endswith(".*"):
        return predicted_name.startswith(gold_name[:-1])
    return predicted_name == gold_name


def false_positives(relations, gold_relations, pair):
    """Relations that claim an in-interval name-level change for a name gold lists as NO_CHANGE"""
    unchanged = [name(gold["from"]) for gold in gold_relations if gold["kind"] == "NO_CHANGE"]
    return [
        item
        for item in relations
        if item["kind"] in NAME_LEVEL
        and any(covers(gold, name(item["from"])) for gold in unchanged)
        and in_interval(item.get("version"), pair)
    ]


def item_false_positive(run_flags):
    """An item is a false positive when more than half of its valid runs are (3 of 5, 2 of 3)"""
    return bool(run_flags) and 2 * sum(map(bool, run_flags)) > len(run_flags)


def precision_recall(predicted, labeled):
    """Micro precision and recall over the labeled answers; both are dicts answer id -> relations"""
    hits = extra = missed = 0
    for answer_id, labels in labeled.items():
        found = {key(r) for r in predicted.get(answer_id) or []}
        truth = {key(r) for r in labels}
        hits += len(found & truth)
        extra += len(found - truth)
        missed += len(truth - found)
    return {
        "answers": len(labeled),
        "true_positives": hits,
        "false_positives": extra,
        "false_negatives": missed,
        "precision": hits / (hits + extra) if hits + extra else None,
        "recall": hits / (hits + missed) if hits + missed else None,
    }


def merged_from(out):
    """Merged relation list of one run from its judge-1, judge-2 and tiebreak-3 files, None until it is complete"""
    passes = []
    for file_name in ("judge-1.json", "judge-2.json", "tiebreak-3.json"):
        path = Path(out) / file_name
        result = json.loads(path.read_text()) if path.exists() else {}
        passes.append(result.get("relations") if result.get("status") == "ok" else None)
    first, second, third = passes
    if first is None or second is None or (needs_third_pass(first, second) and third is None):
        return None
    return merge(first, second, third)
