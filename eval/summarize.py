"""Run record fields from a Claude Code stream-json file.

Usage: python3 eval/summarize.py <stream.jsonl> [--case 1|2|3]

Token and cost values come from the last result event and are Claude Code client estimates.
A value the stream does not provide is null, with the reason in null_reasons, never 0.
"""

import argparse
import json
import sys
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

MAIN_USAGE_FIELDS = [
    "input_tokens",
    "output_tokens",
    "cache_creation_input_tokens",
    "cache_read_input_tokens",
]


def read_events(path):
    events = []
    for line in Path(path).read_text().splitlines():
        if line.strip():
            events.append(json.loads(line))
    return events


def result_chars(content):
    if isinstance(content, str):
        return len(content)
    if isinstance(content, list):
        return sum(
            len(block.get("text", "")) if block.get("type") == "text" else len(json.dumps(block))
            for block in content
        )
    return 0


def tool_calls(events):
    calls = {}
    for event in events:
        content = event.get("message", {}).get("content")
        if not isinstance(content, list):
            continue
        for block in content:
            if block.get("type") == "tool_use":
                calls[block["id"]] = {
                    "id": block["id"],
                    "name": block["name"],
                    "parent_tool_use_id": event.get("parent_tool_use_id"),
                    "result_chars": None,
                    "is_error": None,
                }
            elif block.get("type") == "tool_result" and block.get("tool_use_id") in calls:
                call = calls[block["tool_use_id"]]
                call["result_chars"] = result_chars(block.get("content"))
                call["is_error"] = bool(block.get("is_error"))
    return list(calls.values())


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
    record["web_search_requests"] = server.get("web_search_requests")
    if record["web_search_requests"] is None:
        nulls["main_loop_usage.web_search_requests"] = "usage.server_tool_use.web_search_requests missing"
    return record


def init_check(init, expected):
    if init is None:
        return {"seen": False, "contamination": ["no system/init event"]}
    tools = init.get("tools") or []
    servers = {server.get("name"): server.get("status") for server in init.get("mcp_servers") or []}
    plugins = init.get("plugins") or []
    skills = init.get("skills")
    commands = init.get("slash_commands") or []
    check = {
        "seen": True,
        "model": init.get("model"),
        "permission_mode": init.get("permissionMode"),
        "tools": tools,
        "mcp_servers": servers,
        "plugins": plugins,
        "skills": skills,
        "slash_commands": commands,
        "agents": init.get("agents"),
        "contamination": [],
    }
    if expected is None:
        return check
    flags = check["contamination"]
    allowed = set(expected["tools"])
    prefixes = tuple(f"mcp__{name}__" for name in expected["mcp_servers"])
    flags += [f"unexpected tool {tool}" for tool in tools if tool not in allowed and not tool.startswith(prefixes)]
    flags += [f"missing tool {tool}" for tool in sorted(allowed - set(tools))]
    flags += [f"unexpected MCP server {name}" for name in servers if name not in expected["mcp_servers"]]
    flags += [f"missing MCP server {name}" for name in expected["mcp_servers"] if name not in servers]
    flags += [f"MCP server {name} is {status}" for name, status in servers.items() if status != "connected"]
    flags += [f"unexpected plugin {plugin}" for plugin in plugins]
    if skills is not None:
        flags += [f"unexpected skill {skill}" for skill in skills if skill != expected["skill"]]
    # Plugin skills and commands carry a plugin: prefix
    flags += [f"unexpected plugin command {command}" for command in commands if ":" in command]
    if expected["skill"] not in (skills or []) + commands:
        flags.append(f"missing skill {expected['skill']}")
    return check


def summarize(stream_path, expected=None):
    events = read_events(stream_path)
    nulls = {}
    init = next((e for e in events if e.get("type") == "system" and e.get("subtype") == "init"), None)
    results = [e for e in events if e.get("type") == "result"]
    # A later result can follow a task notification, so the last one counts
    result = results[-1] if results else {}

    calls = tool_calls(events)
    names = by_name(calls)
    per_model, total = model_usage(result, nulls)
    record = {
        "status": None,
        "status_detail": result.get("subtype"),
        "duration_ms": result.get("duration_ms"),
        "duration_api_ms": result.get("duration_api_ms"),
        "num_turns": result.get("num_turns"),
        "total_cost_usd_estimate": result.get("total_cost_usd"),
        "model_usage": per_model,
        "model_usage_total": total,
        "main_loop_usage": main_loop_usage(result, nulls),
        "tool_calls": calls,
        "tool_calls_by_name": names,
        "tool_failures": [call for call in calls if call["is_error"]],
        "web": {
            "search_calls": names.get("WebSearch", {}).get("count", 0),
            "fetch_calls": names.get("WebFetch", {}).get("count", 0),
            "search_errors": names.get("WebSearch", {}).get("errors", 0),
            "fetch_errors": names.get("WebFetch", {}).get("errors", 0),
        },
        "permission_denials": result.get("permission_denials"),
        "init": init_check(init, expected),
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
    return record


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("stream")
    parser.add_argument("--case", choices=["1", "2", "3"], help="check the init event against this case")
    args = parser.parse_args()
    expected = None
    if args.case:
        from run_case import CASES

        expected = CASES[args.case]
    json.dump(summarize(args.stream, expected), sys.stdout, indent=2)
    print()


if __name__ == "__main__":
    main()
