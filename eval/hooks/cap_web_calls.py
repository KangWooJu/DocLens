"""PreToolUse hook for matcher WebSearch|WebFetch: deny calls past a per-session cap.

Environment:
  DOCLENS_EVAL_CAP_DIR       directory for the per-session state files (required)
  DOCLENS_EVAL_MAX_SEARCHES  allowed WebSearch calls per session (required, integer >= 0)
  DOCLENS_EVAL_MAX_FETCHES   allowed WebFetch calls per session (required, integer >= 0)

Fails closed: a missing or invalid setting denies the call, so a broken setup never runs uncapped.
"""

import fcntl
import json
import os
import re
import sys
from pathlib import Path

CAP_VARIABLES = {
    "WebSearch": "DOCLENS_EVAL_MAX_SEARCHES",
    "WebFetch": "DOCLENS_EVAL_MAX_FETCHES",
}


def deny(reason):
    return {
        "hookSpecificOutput": {
            "hookEventName": "PreToolUse",
            "permissionDecision": "deny",
            "permissionDecisionReason": reason,
        }
    }


def decide(event, environ):
    tool = event.get("tool_name")
    if tool not in CAP_VARIABLES:
        return None
    state_dir = environ.get("DOCLENS_EVAL_CAP_DIR")
    cap = environ.get(CAP_VARIABLES[tool], "")
    if not state_dir or not cap.isdigit():
        return deny(f"Call cap not configured for {tool}; call denied")

    # Session id as a file name, anything outside [A-Za-z0-9_-] replaced
    session = re.sub(r"[^A-Za-z0-9_-]", "_", str(event.get("session_id") or "unknown"))
    Path(state_dir).mkdir(parents=True, exist_ok=True)
    with open(Path(state_dir) / f"{session}.json", "a+") as state_file:
        # Lock against parallel tool calls of the same session
        fcntl.flock(state_file, fcntl.LOCK_EX)
        state_file.seek(0)
        text = state_file.read()
        counts = json.loads(text) if text else {}
        used = counts.get(tool, 0)
        if used >= int(cap):
            counts[f"{tool}Denied"] = counts.get(f"{tool}Denied", 0) + 1
            decision = deny(f"Call cap reached: {tool} {used}/{cap} for this run")
        else:
            counts[tool] = used + 1
            decision = None
        state_file.seek(0)
        state_file.truncate()
        json.dump(counts, state_file)
    return decision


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
