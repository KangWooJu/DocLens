"""Run record fields from a Claude Code stream-json file.

Usage: python3 eval/summarize.py <stream.jsonl> [--case 1|2|3]

Token and cost values come from the last result event and are Claude Code client estimates.
A value the stream does not provide is null, with the reason in null_reasons, never 0.
An event shape this file does not know is skipped and counted in unknown_events. When that costs the answer, the
tokens or a tool call, recording_errors says so and run_case.py writes no record.
"""

import argparse
import json
import sys
from collections import Counter
from pathlib import Path

# modelUsage key -> run record key
MODEL_USAGE_FIELDS = {
    "inputTokens": "input_tokens",
    "outputTokens": "output_tokens",
    "cacheCreationInputTokens": "cache_creation_input_tokens",
    "cacheReadInputTokens": "cache_read_input_tokens",
    "webSearchRequests": "web_search_requests",
    "costUSD": "cost_usd_estimate",
}

BASELINES = Path(__file__).resolve().parent / "baselines"

MAIN_USAGE_FIELDS = [
    "input_tokens",
    "output_tokens",
    "cache_creation_input_tokens",
    "cache_read_input_tokens",
]

# Event types and system subtypes seen in Claude Code 2.1.335 to 2.1.341 streams
KNOWN_EVENTS = {"assistant", "user", "result", "rate_limit_event", "tool_progress"} | {
    f"system/{subtype}"
    for subtype in (
        "init",
        "thinking_tokens",
        "task_summary",
        "post_turn_summary",
        "permission_denied",
        "notification",
    )
}
KNOWN_BLOCKS = {"text", "thinking", "redacted_thinking", "tool_use", "tool_result"}
NOT_AN_EVENT = "not a JSON object"


def parse_event(line):
    """The event of a stream line; a line that is no JSON object (for example cut off by a kill) stays countable"""
    try:
        event = json.loads(line)
    except ValueError:
        event = None
    return event if isinstance(event, dict) else {"type": NOT_AN_EVENT}


def read_numbered_events(path):
    """(line number from 1, event) for every non-blank line"""
    return [
        (number, parse_event(line))
        # Not splitlines(): JSON text may hold U+2028 or U+0085 unescaped
        for number, line in enumerate(Path(path).read_text().split("\n"), start=1)
        if line.strip()
    ]


def read_events(path):
    return [event for _, event in read_numbered_events(path)]


def read_times(stream_path):
    """{line number: ms since process start} from stream-times.jsonl next to the stream, or None"""
    path = Path(stream_path).with_name("stream-times.jsonl")
    if not path.is_file():
        return None
    return {entry["line"]: entry["t_ms"] for entry in map(json.loads, path.read_text().splitlines())}


def content_blocks(event):
    """Content blocks of an event; none when message is not an object (system/permission_denied has a string)"""
    message = event.get("message")
    content = message.get("content") if isinstance(message, dict) else None
    return [block for block in content if isinstance(block, dict)] if isinstance(content, list) else []


def shape_differences(event):
    """How an event differs from the known shapes, as short texts"""
    kind = event.get("type")
    if kind == NOT_AN_EVENT:
        return [f"line is {NOT_AN_EVENT}"]
    name = f"system/{event.get('subtype')}" if kind == "system" else str(kind)
    if name not in KNOWN_EVENTS:
        return [f"unknown event {name} with keys {', '.join(sorted(event))}"]
    if kind not in ("assistant", "user"):
        return []
    message = event.get("message")
    if not isinstance(message, dict):
        return [f"{name} event: message is {type(message).__name__}, not an object"]
    content = message.get("content")
    if isinstance(content, str):
        return []
    if not isinstance(content, list):
        return [f"{name} event: content is {type(content).__name__}, not a list"]
    kinds = {str(block.get("type")) if isinstance(block, dict) else type(block).__name__ for block in content}
    return [f"{name} event: unknown content block {block}" for block in sorted(kinds - KNOWN_BLOCKS)]


def unknown_events(numbered):
    """{difference: count and first line} of the skipped shapes"""
    shapes = {}
    for line, event in numbered:
        for difference in shape_differences(event):
            shapes.setdefault(difference, {"count": 0, "first_line": line})["count"] += 1
    return shapes


def result_chars(content):
    if isinstance(content, str):
        return len(content)
    if isinstance(content, list):
        return sum(
            len(block.get("text", "")) if block.get("type") == "text" else len(json.dumps(block))
            for block in content
        )
    return 0


def result_text(content):
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "".join(block.get("text", "") for block in content if block.get("type") == "text")
    return ""


def readiness(content):
    """readiness field of a DocLens JSON tool result, or None"""
    try:
        return json.loads(result_text(content)).get("readiness")
    except (ValueError, AttributeError):
        return None


def fallback(content):
    """Search fallback of a search_docs result: retrieval.reason, or used vs requested when no reason is given"""
    try:
        retrieval = json.loads(result_text(content)).get("retrieval")
    except (ValueError, AttributeError):
        return None
    if not isinstance(retrieval, dict):
        return None
    if retrieval.get("reason"):
        return retrieval["reason"]
    if retrieval.get("used") != retrieval.get("requested"):
        return f"USED_{retrieval.get('used')}"
    return None


def tool_calls(numbered, times=None):
    """Tool calls in stream order; with times, receive times of tool_use and tool_result and their latency"""
    times = times or {}
    calls = {}
    for line, event in numbered:
        for block in content_blocks(event):
            if block.get("type") == "tool_use":
                calls[block["id"]] = {
                    "id": block["id"],
                    "name": block["name"],
                    "parent_tool_use_id": event.get("parent_tool_use_id"),
                    "result_chars": None,
                    "is_error": None,
                    "t_use_ms": times.get(line),
                    "t_result_ms": None,
                    "latency_ms": None,
                }
                if block["name"] == "WebFetch":
                    calls[block["id"]]["url"] = (block.get("input") or {}).get("url")
            elif block.get("type") == "tool_result" and block.get("tool_use_id") in calls:
                call = calls[block["tool_use_id"]]
                call["result_chars"] = result_chars(block.get("content"))
                call["is_error"] = bool(block.get("is_error"))
                call["t_result_ms"] = times.get(line)
                if call["t_use_ms"] is not None and call["t_result_ms"] is not None:
                    call["latency_ms"] = call["t_result_ms"] - call["t_use_ms"]
                if call["name"].endswith("__get_status"):
                    call["readiness"] = readiness(block.get("content"))
                if call["name"].endswith("__search_docs"):
                    call["fallback"] = fallback(block.get("content"))
                if call["is_error"]:
                    call["error_text"] = result_text(block.get("content"))[:300]
    return list(calls.values())


def tool_refusals(events, result, calls):
    """Refused tool calls with the reason: permission mode (system/permission_denied) or a hook (tool result)"""
    denied = {e.get("tool_use_id"): e for e in events if e.get("subtype") == "permission_denied"}
    reported = {denial.get("tool_use_id"): denial for denial in result.get("permission_denials") or []}
    by_id = {call["id"]: call for call in calls}
    refusals = []
    for call_id in dict.fromkeys([*denied, *reported]):
        event, denial = denied.get(call_id, {}), reported.get(call_id, {})
        text = event.get("message") or by_id.get(call_id, {}).get("error_text") or ""
        refusals.append(
            {
                "tool_use_id": call_id,
                "tool": event.get("tool_name") or denial.get("tool_name"),
                "input": denial.get("tool_input"),
                "reason_type": event.get("decision_reason_type") or ("hook" if "hook error" in text else None),
                # The rest of the message is advice to the agent
                "reason": text.split(" IMPORTANT:")[0][:300] or None,
            }
        )
    return refusals


def recording_errors(numbered, result, record):
    """Values the analysis cannot do without that were not read from the stream"""
    errors = [
        f"line {line}: {difference}"
        for line, event in numbered
        if event.get("type") in ("assistant", "user") and not isinstance(event.get("message"), dict)
        for difference in shape_differences(event)
    ]
    seen = {call["id"] for call in record["tool_calls"]}
    errors += [
        f"refused tool call {refusal['tool_use_id']} is not in the stream"
        for refusal in record["tool_refusals"]
        if refusal["tool_use_id"] not in seen
    ]
    if record["status"] in ("success", "empty_answer"):
        if "result" not in result:
            errors.append("result event has no answer field")
        errors += [
            f"{name} not read"
            for name in ("main_loop_usage", "model_usage_total")
            if any((record[name] or {}).get(key) is None for key in MAIN_USAGE_FIELDS)
        ]
    return errors


def union_ms(intervals):
    """Total length of the union of (start, end) intervals; parallel tool calls overlap"""
    total, start, end = 0, None, None
    for low, high in sorted(intervals):
        if end is None or low > end:
            total += 0 if end is None else end - start
            start, end = low, high
        else:
            end = max(end, high)
    return total + (0 if end is None else end - start)


def timing(numbered, times, calls, nulls):
    """Times in ms since the claude process started, from stream-times.jsonl"""
    if times is None:
        nulls["timing"] = "no stream-times.jsonl next to the stream (run before timing was recorded)"
        return None
    init_ms = next(
        (times.get(line) for line, e in numbered if e.get("type") == "system" and e.get("subtype") == "init"), None
    )
    result_ms = next((times.get(line) for line, e in reversed(numbered) if e.get("type") == "result"), None)
    # Main loop calls only; a subagent's calls run inside its parent call
    main = [call for call in calls if call["parent_tool_use_id"] is None]
    waits = [(call["t_use_ms"], call["t_result_ms"]) for call in main if call["latency_ms"] is not None]
    statuses = [call for call in calls if call["name"].endswith("__get_status")]
    ready = [
        call["t_result_ms"]
        for call in statuses
        if call.get("readiness") in ("READY", "READY_STALE") and call["t_result_ms"] is not None
    ]
    record = {
        "init_ms": init_ms,
        "first_tool_call_ms": next((call["t_use_ms"] for call in calls if call["t_use_ms"] is not None), None),
        "result_ms": result_ms,
        "tool_wait_ms": union_ms(waits),
        "model_ms": None,
        "mcp_ready_ms": min(ready) if ready else None,
        "get_status_calls": len(statuses),
        "unanswered_tool_calls": [call["id"] for call in main if call["t_result_ms"] is None],
    }
    if init_ms is not None and result_ms is not None:
        # Model generation plus Claude Code overhead between init and the result event
        record["model_ms"] = result_ms - init_ms - record["tool_wait_ms"]
    for key, reason in [
        ("init_ms", "no system/init event"),
        ("first_tool_call_ms", "no tool call"),
        ("result_ms", "no result event"),
        ("model_ms", "init or result time missing"),
        ("mcp_ready_ms", "no get_status result with readiness READY or READY_STALE"),
    ]:
        if record[key] is None:
            nulls[f"timing.{key}"] = reason
    return record


def context_tokens(usage):
    return sum(usage.get(key) or 0 for key in MAIN_USAGE_FIELDS if key != "output_tokens")


def input_breakdown(events, main_model, per_model, main_loop, nulls):
    """Main loop input per API call split as in Phase 0: fixed instructions, conversation growth, other models

    context_k = input + cache_creation + cache_read of call k, one call per message.id.
    instructions = context_1 x calls: system prompt, tools, skill and question re-sent in every call.
    growth = what each step adds (tool results and own replies) times the calls after it.
    Per-call output_tokens in the stream are partial, so tool results and own replies stay one bucket.
    """
    order, usage = [], {}
    for event in events:
        if event.get("type") != "assistant" or event.get("parent_tool_use_id"):
            continue
        message = event.get("message")
        if not isinstance(message, dict):
            continue
        if message.get("id") not in usage:
            order.append(message.get("id"))
        usage[message.get("id")] = message.get("usage") or {}
    if not order:
        nulls["input_breakdown"] = "no main loop assistant message"
        return None
    context = [context_tokens(usage[message_id]) for message_id in order]
    n = len(context)
    record = {
        "calls": n,
        "context_per_call": context,
        "main_input": sum(context),
        "instructions": context[0] * n,
        "growth": sum((context[j + 1] - context[j]) * (n - 1 - j) for j in range(n - 1)),
        "other_models": None,
        "other_model_input": None,
        "check_vs_result_usage": None,
    }
    if per_model is None or main_model is None:
        nulls["input_breakdown.other_model_input"] = "no modelUsage or no main model in the init event"
    else:
        other = {model: u for model, u in per_model.items() if model != main_model}
        record["other_models"] = sorted(other)
        # Page processing: WebFetch summaries and other models' calls
        record["other_model_input"] = sum(
            (u["input_tokens"] or 0) + (u["cache_creation_input_tokens"] or 0) + (u["cache_read_input_tokens"] or 0)
            for u in other.values()
        )
    if main_loop is None:
        nulls["input_breakdown.check_vs_result_usage"] = "result event has no usage"
    else:
        # 0 when the per-call sums match the result event's main loop usage
        record["check_vs_result_usage"] = record["main_input"] - context_tokens(main_loop)
    return record


def by_name(calls):
    names = {}
    for call in calls:
        entry = names.setdefault(call["name"], {"count": 0, "result_chars": 0, "errors": 0})
        entry["count"] += 1
        entry["result_chars"] += call["result_chars"] or 0
        entry["errors"] += 1 if call["is_error"] else 0
    return names


def model_usage(result, nulls):
    raw = result.get("modelUsage")
    if not isinstance(raw, dict):
        nulls["model_usage"] = "result event has no modelUsage"
        nulls["model_usage_total"] = "result event has no modelUsage"
        return None, None
    per_model = {
        model: {key: usage.get(source) for source, key in MODEL_USAGE_FIELDS.items()}
        for model, usage in raw.items()
    }
    total = {}
    for key in MODEL_USAGE_FIELDS.values():
        values = [usage[key] for usage in per_model.values()]
        if values and None not in values:
            total[key] = sum(values)
        else:
            total[key] = None
            nulls[f"model_usage_total.{key}"] = f"{key} missing for at least one model"
    return per_model, total


def main_loop_usage(result, nulls):
    usage = result.get("usage")
    if not isinstance(usage, dict):
        nulls["main_loop_usage"] = "result event has no usage"
        return None
    record = {}
    for key in MAIN_USAGE_FIELDS:
        record[key] = usage.get(key)
        if record[key] is None:
            nulls[f"main_loop_usage.{key}"] = f"usage.{key} missing"
    server = usage.get("server_tool_use") or {}
    for key in ["web_search_requests", "web_fetch_requests"]:
        record[key] = server.get(key)
        if record[key] is None:
            nulls[f"main_loop_usage.{key}"] = f"usage.server_tool_use.{key} missing"
    return record


def load_baseline(version):
    """Clean init of a trivial run with this Claude Code version, or None"""
    path = BASELINES / f"init-{version}.json"
    return json.loads(path.read_text()) if version and path.is_file() else None


def plugin_source(plugin):
    return plugin if isinstance(plugin, str) else plugin.get("source") or plugin.get("name") or json.dumps(plugin)


def unexpected(kind, names, allowed):
    return [f"unexpected {kind} {name}" for name in names if name not in allowed]


def init_check(init, expected, nulls):
    if init is None:
        return {"seen": False, "contamination": ["no system/init event"]}
    tools = init.get("tools") or []
    servers = {server.get("name"): server.get("status") for server in init.get("mcp_servers") or []}
    plugins = [plugin_source(plugin) for plugin in init.get("plugins") or []]
    skills = init.get("skills") or []
    commands = init.get("slash_commands") or []
    agents = init.get("agents") or []
    version = init.get("claude_code_version")
    baseline = load_baseline(version)
    check = {
        "seen": True,
        "claude_code_version": version,
        "model": init.get("model"),
        "permission_mode": init.get("permissionMode"),
        "tools": tools,
        "missing_tools": [],
        "mcp_servers": servers,
        "plugins": plugins,
        "skills": skills,
        "slash_commands": commands,
        "agents": agents,
        "baseline": f"init-{version}.json" if baseline else None,
        "contamination": [],
    }
    if expected is None:
        return check
    flags = check["contamination"]
    prefixes = tuple(f"mcp__{name}__" for name in expected["mcp_servers"])
    flags += [
        f"unexpected tool {tool}" for tool in tools if tool not in expected["tools"] and not tool.startswith(prefixes)
    ]
    # Not contamination: WebFetch can be served by the web-fetch subagent instead
    check["missing_tools"] = [tool for tool in expected["tools"] if tool not in tools]
    flags += unexpected("MCP server", servers, expected["mcp_servers"])
    flags += [f"missing MCP server {name}" for name in expected["mcp_servers"] if name not in servers]
    flags += [f"MCP server {name} is {status}" for name, status in servers.items() if status != "connected"]
    flags += [f"unexpected plugin {source}" for source in plugins if not source.endswith("@builtin")]
    if expected["skill"] not in skills + commands:
        flags.append(f"missing skill {expected['skill']}")
    if baseline is None:
        nulls["init.baseline"] = f"no eval/baselines/init-{version}.json; skills, commands and agents not checked"
        return check
    flags += unexpected("skill", skills, set(baseline["skills"]) | {expected["skill"]})
    flags += unexpected("slash command", commands, set(baseline["slash_commands"]) | {expected["skill"]})
    flags += unexpected("agent", agents, set(baseline["agents"]))
    return check


def summarize(stream_path, expected=None):
    numbered = read_numbered_events(stream_path)
    events = [event for _, event in numbered]
    times = read_times(stream_path)
    nulls = {}
    init = next((e for e in events if e.get("type") == "system" and e.get("subtype") == "init"), None)
    results = [e for e in events if e.get("type") == "result"]
    # A later result can follow a task notification, so the last one counts
    result = results[-1] if results else {}

    calls = tool_calls(numbered, times)
    names = by_name(calls)
    per_model, total = model_usage(result, nulls)
    main_loop = main_loop_usage(result, nulls)
    record = {
        "status": None,
        "status_detail": result.get("subtype"),
        "duration_ms": result.get("duration_ms"),
        "duration_api_ms": result.get("duration_api_ms"),
        "num_turns": result.get("num_turns"),
        "total_cost_usd_estimate": result.get("total_cost_usd"),
        "model_usage": per_model,
        "model_usage_total": total,
        "main_loop_usage": main_loop,
        "input_breakdown": input_breakdown(events, (init or {}).get("model"), per_model, main_loop, nulls),
        "timing": timing(numbered, times, calls, nulls),
        "tool_calls": calls,
        "tool_calls_by_name": names,
        "tool_failures": [call for call in calls if call["is_error"]],
        # Search fallback reason -> count over all search_docs results; any is an infrastructure error (design §3.2)
        "fallbacks": dict(Counter(call["fallback"] for call in calls if call.get("fallback"))),
        "web": {
            "search_calls": names.get("WebSearch", {}).get("count", 0),
            "fetch_calls": names.get("WebFetch", {}).get("count", 0),
            "search_errors": names.get("WebSearch", {}).get("errors", 0),
            "fetch_errors": names.get("WebFetch", {}).get("errors", 0),
        },
        "permission_denials": result.get("permission_denials"),
        "tool_refusals": tool_refusals(events, result, calls),
        "unknown_events": unknown_events(numbered),
        "init": init_check(init, expected, nulls),
        "answer_path": None,
        "null_reasons": nulls,
    }
    for key in ["duration_ms", "duration_api_ms", "num_turns", "total_cost_usd_estimate", "permission_denials"]:
        if record[key] is None:
            nulls[key] = "no result event" if not result else f"result event has no {key}"

    answer = result.get("result")
    if not result:
        record["status"] = "instrumentation_error"
        nulls["status_detail"] = "no result event"
    elif result.get("is_error") or result.get("subtype") != "success":
        record["status"] = "error"
        record["error_text"] = str(result.get("result") or result.get("subtype"))[:300]
    elif not (answer or "").strip():
        record["status"] = "empty_answer"
    else:
        record["status"] = "success"
    if (answer or "").strip():
        answer_path = Path(stream_path).with_name("answer.md")
        answer_path.write_text(answer)
        record["answer_path"] = str(answer_path)
    else:
        nulls["answer_path"] = "no answer text in the result event"
    record["recording_errors"] = recording_errors(numbered, result, record)
    return record


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("stream")
    parser.add_argument("--case", choices=["1", "2", "3", "4"], help="check the init event against this case")
    args = parser.parse_args()
    expected = None
    if args.case:
        from run_case import CASES

        expected = CASES[args.case]
    json.dump(summarize(args.stream, expected), sys.stdout, indent=2)
    print()


if __name__ == "__main__":
    main()
