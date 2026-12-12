"""PreToolUse and PostToolUse hook: deny calls past a per-session cap, and WebFetch URLs off an allowlist.

Environment:
  DOCLENS_EVAL_CAP_DIR       directory for the per-session state files (required)
  DOCLENS_EVAL_MAX_SEARCHES  allowed WebSearch calls per session (required, integer >= 0)
  DOCLENS_EVAL_MAX_FETCHES   allowed WebFetch calls per session (required, integer >= 0)
  DOCLENS_EVAL_FETCH_PREFIXES  comma separated URL prefixes without scheme, each ending in "/"; when set,
                             WebFetch is allowed only below one of them after URL normalization (Phase 6 arms)
  DOCLENS_EVAL_MAX_DOCLENS_CALLS   allowed capped DocLens calls per session (required for those tools)
  DOCLENS_EVAL_MAX_DOCLENS_TOKENS  allowed estimated result tokens of those calls (required for those tools)

Capped DocLens calls are search_docs, get_document_section and the two graph tools; get_status and list_versions
are not capped. PostToolUse adds a capped call's result characters / 4 (rounded up) to the token count, and the
next call is denied once a cap is reached. A denied call is not counted.

Fails closed: a missing or invalid setting denies the call, so a broken setup never runs uncapped.
"""

import fcntl
import json
import os
import posixpath
import re
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit

CAP_VARIABLES = {
    "WebSearch": "DOCLENS_EVAL_MAX_SEARCHES",
    "WebFetch": "DOCLENS_EVAL_MAX_FETCHES",
}

CAPPED_DOCLENS_TOOLS = ("search_docs", "get_document_section", "get_version_changes", "trace_property_migration")


def deny(reason):
    return {
        "hookSpecificOutput": {
            "hookEventName": "PreToolUse",
            "permissionDecision": "deny",
            "permissionDecisionReason": reason,
        }
    }


def capped_doclens(tool):
    return tool.startswith("mcp__") and tool.rsplit("__", 1)[-1] in CAPPED_DOCLENS_TOOLS


def normalized_url(url):
    """Host and path of an https URL with escapes and dot segments resolved, None when it cannot be checked"""
    try:
        parts = urlsplit(str(url).strip())
        port = parts.port
    except ValueError:
        return None
    if parts.scheme.lower() != "https" or not parts.hostname or "@" in parts.netloc or port:
        return None
    path = parts.path
    # Decoded until stable, so %252F cannot hide a separator or a dot segment
    for _ in range(5):
        decoded = unquote(path)
        if decoded == path:
            break
        path = decoded
    else:
        return None
    if "\\" in path:
        return None
    resolved = posixpath.normpath("/" + path.lstrip("/"))
    if path.endswith("/") and resolved != "/":
        resolved += "/"
    return parts.hostname.lower() + resolved


def url_allowed(url, prefixes):
    """True when the normalized URL is below one of the prefixes; each prefix ends at a / boundary"""
    target = normalized_url(url)
    return target is not None and any(prefix.endswith("/") and target.startswith(prefix) for prefix in prefixes)


def tokens(response):
    """Estimated tokens of a tool result: its characters / 4, rounded up"""
    if isinstance(response, dict) and "content" in response:
        response = response["content"]
    if isinstance(response, list):
        chars = sum(
            len(block.get("text", ""))
            if isinstance(block, dict) and block.get("type") == "text"
            else len(json.dumps(block))
            for block in response
        )
    elif isinstance(response, str):
        chars = len(response)
    else:
        chars = len(json.dumps(response))
    return -(-chars // 4)


def limit(environ, name):
    value = environ.get(name, "")
    return int(value) if value.isdigit() else None


def update(state_dir, session, change):
    """Applies change(counts) to the session's state under a lock and returns its decision"""
    Path(state_dir).mkdir(parents=True, exist_ok=True)
    with open(Path(state_dir) / f"{session}.json", "a+") as state_file:
        # Lock against parallel tool calls of the same session
        fcntl.flock(state_file, fcntl.LOCK_EX)
        state_file.seek(0)
        text = state_file.read()
        counts = json.loads(text) if text else {}
        decision = change(counts)
        state_file.seek(0)
        state_file.truncate()
        json.dump(counts, state_file)
    return decision


def decide(event, environ):
    tool = str(event.get("tool_name") or "")
    doclens = capped_doclens(tool)
    if tool not in CAP_VARIABLES and not doclens:
        return None
    state_dir = environ.get("DOCLENS_EVAL_CAP_DIR")
    if doclens:
        calls_cap = limit(environ, "DOCLENS_EVAL_MAX_DOCLENS_CALLS")
        tokens_cap = limit(environ, "DOCLENS_EVAL_MAX_DOCLENS_TOKENS")
    else:
        calls_cap, tokens_cap = limit(environ, CAP_VARIABLES[tool]), 0
    if not state_dir or calls_cap is None or tokens_cap is None:
        return deny(f"Call cap not configured for {tool}; call denied")

    # Session id as a file name, anything outside [A-Za-z0-9_-] replaced
    session = re.sub(r"[^A-Za-z0-9_-]", "_", str(event.get("session_id") or "unknown"))
    key = "DocLens" if doclens else tool

    if event.get("hook_event_name") == "PostToolUse":
        if doclens:
            added = tokens(event.get("tool_response"))

            def add_tokens(counts):
                counts["DocLensTokens"] = counts.get("DocLensTokens", 0) + added

            update(state_dir, session, add_tokens)
        return None

    url = (event.get("tool_input") or {}).get("url")
    prefixes = environ.get("DOCLENS_EVAL_FETCH_PREFIXES")
    if tool == "WebFetch" and prefixes is not None and not url_allowed(url, prefixes.split(",")):

        def deny_url(counts):
            counts["WebFetchUrlDenied"] = counts.get("WebFetchUrlDenied", 0) + 1
            counts.setdefault("deniedUrls", []).append(str(url))
            return deny(f"WebFetch URL outside the allowlist for this run: {url}")

        return update(state_dir, session, deny_url)

    def count(counts):
        used = counts.get(key, 0)
        spent = counts.get("DocLensTokens", 0)
        if used >= calls_cap or (doclens and spent >= tokens_cap):
            counts[f"{key}Denied"] = counts.get(f"{key}Denied", 0) + 1
            if doclens:
                return deny(f"Call cap reached: DocLens {used}/{calls_cap} calls, {spent}/{tokens_cap} tokens")
            return deny(f"Call cap reached: {tool} {used}/{calls_cap} for this run")
        counts[key] = used + 1
        if tool == "WebFetch":
            counts.setdefault("fetchedUrls", []).append(str(url))
        return None

    return update(state_dir, session, count)


def main():
    try:
        decision = decide(json.load(sys.stdin), os.environ)
    except Exception as error:
        # A crashed hook would let the call through, so any error denies it
        decision = deny(f"Call cap hook failed ({type(error).__name__}); call denied")
    if decision:
        print(json.dumps(decision))


if __name__ == "__main__":
    main()
