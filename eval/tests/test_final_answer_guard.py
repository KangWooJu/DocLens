import json
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

HOOK = Path(__file__).resolve().parents[1] / "hooks" / "final_answer_guard.py"


class FinalAnswerGuardTests(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)
        self.env = {
            "DOCLENS_EVAL_GUARD_DIR": self.dir,
            "DOCLENS_EVAL_GUARD_MIN_CHARS": "400",
            "DOCLENS_EVAL_GUARD_MAX_BLOCKS": "1",
        }

    def call(self, event=None, env=None, stdin=None):
        event = {"session_id": "s-1", "hook_event_name": "Stop", "stop_hook_active": False} | (event or {})
        completed = subprocess.run(
            [sys.executable, str(HOOK)],
            input=stdin if stdin is not None else json.dumps(event),
            env=self.env if env is None else env,
            capture_output=True,
            text=True,
            check=True,
        )
        if not completed.stdout.strip():
            return "stop"
        return json.loads(completed.stdout)["decision"]

    def state(self):
        return json.loads((Path(self.dir) / "s-1.json").read_text())

    def test_blocks_a_progress_note_once(self):
        note = {"last_assistant_message": "Docs checked, now writing the answer."}

        self.assertEqual(self.call(note), "block")
        self.assertEqual(self.call(note), "stop")
        self.assertEqual((self.state()["checks"], self.state()["blocks"]), (2, 1))

    def test_lets_answers_stop(self):
        self.assertEqual(self.call({"last_assistant_message": "x" * 400}), "stop")
        self.assertEqual(self.call({"last_assistant_message": "8080, see https://docs.example/port"}), "stop")
        self.assertEqual(self.state()["blocks"], 0)

    def test_reads_the_transcript_when_the_event_has_no_message(self):
        transcript = Path(self.dir) / "t.jsonl"
        lines = [
            {"type": "assistant", "message": {"content": [{"type": "text", "text": "x" * 500}]}},
            {"type": "assistant", "message": {"content": [{"type": "tool_use", "name": "WebFetch"}]}},
            {"type": "assistant", "isSidechain": True, "message": {"content": [{"type": "text", "text": "y" * 500}]}},
            {"type": "assistant", "message": {"content": [{"type": "text", "text": "Writing the answer now."}]}},
        ]
        transcript.write_text("\n".join(json.dumps(line) for line in lines) + "\n")

        self.assertEqual(self.call({"transcript_path": str(transcript)}), "block")
        self.assertEqual(self.state()["source"], "transcript")

    def test_fails_open(self):
        self.assertEqual(self.call({"last_assistant_message": "short"}, env={"DOCLENS_EVAL_GUARD_DIR": self.dir}), "stop")
        self.assertEqual(self.state()["errors"], 1)
        self.assertEqual(self.call(stdin="not json"), "stop")
        self.assertIn("JSONDecodeError", (Path(self.dir) / "errors.log").read_text())
        self.assertEqual(self.call({"transcript_path": "/nonexistent/t.jsonl"}), "stop")
        self.assertEqual(self.state()["unavailable"], 1)


if __name__ == "__main__":
    unittest.main()
