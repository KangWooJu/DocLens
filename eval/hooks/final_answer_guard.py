"""Stop hook: block the stop once when the last assistant message is a progress note, not the answer.

A progress note here is a message shorter than DOCLENS_EVAL_GUARD_MIN_CHARS characters with no link
("http"). Every case gets the same hook, so the guard does not favour one method.

Environment:
  DOCLENS_EVAL_GUARD_DIR        directory for the per-session state files (required)
  DOCLENS_EVAL_GUARD_MIN_CHARS  messages shorter than this count as progress notes (required, integer >= 0)
  DOCLENS_EVAL_GUARD_MAX_BLOCKS blocks allowed per session (required, integer >= 0)

Fails open: a missing setting, an unreadable message or any error lets the run stop as it would without
the hook, and the state file counts it under "errors" or "unavailable".
"""

import fcntl
import json
import os
import re
import sys
from pathlib import Path

REASON = (
    "Your last message is a progress note, not the answer. Write the complete final answer now, "
    "in the format the skill asks for. If that message already was your complete answer, repeat it unchanged."
)


def message_text(message):
    content = message.get("content")
    if isinstance(content, str):
        return content
    return "".join(block.get("text", "") for block in content or [] if block.get("type") == "text")


def last_assistant_text(event):
    """Text of the last main loop assistant message and where it came from, or (None, reason)"""
    if isinstance(event.get("last_assistant_message"), str):
        return event["last_assistant_message"], "event"
    path = event.get("transcript_path")
    if not path or not Path(path).is_file():
        return None, "no transcript"
    text = None
    for line in Path(path).read_text().splitlines():
        entry = json.loads(line) if line.strip() else {}
        if entry.get("type") != "assistant" or entry.get("isSidechain"):
            continue
        # One API message arrives as several entries, one per content block; text blocks
        # after a tool call start a new message
        part = message_text(entry.get("message") or {})
        if any(block.get("type") == "tool_use" for block in (entry.get("message") or {}).get("content") or []):
            text = None
        elif part:
            text = part if text is None else text + part
    return text, "transcript"


def decide(event, environ):
    state_dir = environ.get("DOCLENS_EVAL_GUARD_DIR")
    min_chars = environ.get("DOCLENS_EVAL_GUARD_MIN_CHARS", "")
    max_blocks = environ.get("DOCLENS_EVAL_GUARD_MAX_BLOCKS", "")
    if not state_dir:
        return None
    session = re.sub(r"[^A-Za-z0-9_-]", "_", str(event.get("session_id") or "unknown"))
    Path(state_dir).mkdir(parents=True, exist_ok=True)
    with open(Path(state_dir) / f"{session}.json", "a+") as state_file:
        fcntl.flock(state_file, fcntl.LOCK_EX)
        state_file.seek(0)
        text = state_file.read()
        state = json.loads(text) if text else {"checks": 0, "blocks": 0, "unavailable": 0, "errors": 0}
        state["checks"] += 1
        decision = None
        if not (min_chars.isdigit() and max_blocks.isdigit()):
            state["errors"] += 1
        else:
            message, source = last_assistant_text(event)
            if message is None:
                state["unavailable"] += 1
                state["unavailable_reason"] = source
            else:
                state["last_chars"] = len(message.strip())
                state["source"] = source
                note = len(message.strip()) < int(min_chars) and "http" not in message
                if note and state["blocks"] < int(max_blocks):
                    state["blocks"] += 1
                    decision = {"decision": "block", "reason": REASON}
        state_file.seek(0)
        state_file.truncate()
        json.dump(state, state_file)
    return decision


def main():
    try:
        decision = decide(json.load(sys.stdin), os.environ)
    except Exception as error:
        # A crashed guard must not change the run; it is counted in a separate file
        state_dir = os.environ.get("DOCLENS_EVAL_GUARD_DIR")
        if state_dir:
            Path(state_dir).mkdir(parents=True, exist_ok=True)
            with open(Path(state_dir) / "errors.log", "a") as log:
                log.write(f"{type(error).__name__}: {error}\n")
        decision = None
    if decision:
        print(json.dumps(decision))


if __name__ == "__main__":
    main()
