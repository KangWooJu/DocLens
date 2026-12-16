"""Valid or invalid run (design §3.5): only infrastructure errors make a run invalid; agent-caused errors are graded.

Invalid: instrumentation error, harness or CLI error, API 5xx/429/overload, MCP server not connected or closed
during the run, any search fallback, a WebFetch of a URL off the run's allowlist that went through, answer model
or Claude Code version different from the freeze, DISABLE_AUTOUPDATER not 1.
Valid but counted: tool error codes, hook denials (caps, URL allowlist), WebFetch errors such as 404, timeout.
"""

import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent / "hooks"))

from cap_web_calls import url_allowed  # noqa: E402

API_ERROR = re.compile(r"API Error: (?:5\d\d|429)|overloaded|rate[ _-]?limit", re.IGNORECASE)
MCP_CLOSED = re.compile(r"Connection closed|not connected|MCP server .* (?:failed|disconnected)", re.IGNORECASE)
HOOK_DENIAL = re.compile(r"Call cap reached|outside the allowlist|cap not configured|cap hook failed")


def classify(record, freeze=None):
    """{"valid", "reasons" (infrastructure, empty when valid), "agent" (counts of graded errors)}"""
    reasons = []
    status = record.get("status")
    init = record.get("init") or {}
    calls = record.get("tool_calls") or []
    configuration = record.get("configuration") or {}

    if status == "instrumentation_error":
        reasons.append("instrumentation_error")
    elif status == "error":
        reasons.append("api_error" if API_ERROR.search(record.get("error_text") or "") else "cli_error")
    servers = init.get("mcp_servers") or {}
    for name in (configuration.get("mcp") or {}).get("mcpServers") or {}:
        if servers.get(name) != "connected":
            reasons.append("mcp_not_connected")
    if any(call["name"].startswith("mcp__") and MCP_CLOSED.search(call.get("error_text") or "") for call in calls):
        reasons.append("mcp_closed")
    if record.get("fallbacks"):
        reasons.append("fallback")
    prefixes = configuration.get("fetch_prefixes")
    if prefixes is not None:
        fetched = [call.get("url") for call in calls if call["name"] == "WebFetch" and not call.get("is_error")]
        if any(not url_allowed(url, prefixes) for url in fetched):
            reasons.append("off_allowlist_fetch")
    if freeze:
        if init.get("model") != freeze.get("model"):
            reasons.append("model_mismatch")
        if configuration.get("claude_version") != freeze.get("claude_version"):
            reasons.append("cli_mismatch")
        if configuration.get("disable_autoupdater") != "1":
            reasons.append("autoupdater_on")

    errors = [call for call in calls if call.get("is_error")]
    denials = [call for call in errors if HOOK_DENIAL.search(call.get("error_text") or "")]
    return {
        "valid": not reasons,
        "reasons": sorted(set(reasons)),
        "agent": {
            "tool_errors": len(errors) - len(denials),
            "hook_denials": len(denials),
            "web_fetch_errors": sum(1 for call in errors if call["name"] == "WebFetch" and call not in denials),
            "timeout": status == "timeout",
        },
    }


def invalid_share(results):
    """Share of invalid runs among classified runs, None without runs"""
    return sum(1 for result in results if not result["valid"]) / len(results) if results else None
