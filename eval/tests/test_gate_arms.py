import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import run_batch  # noqa: E402
import run_case  # noqa: E402
from summarize import summarize  # noqa: E402

RUN_DIR = Path("/Users/Shared/doclens-eval/active/V01-cBp-r1")
ARM_OPTIONS = ["--jar", "/x/mcp.jar", "--doclens-cache", "/c", "--doclens-model-dir", "/m", "--dry-run"]
# The gate arm Skills, derived from the product Skill at ac439be (B differs in two lines).
# They stay as measured while the product Skill moves on.
FROZEN_SKILLS = {
    "B": "ac740b64dddfd960dece961d9081f6c360a0fba8179978620cd9f405081e1022",
    "Bp": "bc2654f4772d6fd28f24b0aa84cafb4e19d3850784a76b1703a4bba17e79a0c7",
}


def arm_args(case, *extra):
    return run_case.parse_args(["--case", case, "--question", "q", *ARM_OPTIONS, *extra])


class ArmCaseTests(unittest.TestCase):
    def test_b_prime_command_settings_and_server_environment(self):
        args = arm_args("Bp", "--version-pair", "3.5.16,4.1.2")
        cmd = run_case.command("Bp", args, RUN_DIR)
        files = run_case.prepare("Bp", args, RUN_DIR)

        self.assertIn("/research q", cmd)
        self.assertNotIn("WebSearch", cmd[cmd.index("--tools") + 1].split(","))
        allowed = cmd[cmd.index("--allowedTools") + 1].split(",")
        self.assertNotIn("WebFetch(domain:docs.spring.io)", allowed)
        self.assertNotIn("WebSearch", allowed)
        env = json.loads(files[RUN_DIR / "out" / "mcp.json"])["mcpServers"]["doclens"]["env"]
        self.assertEqual(
            env,
            {
                "DOCLENS_CACHE": "/c",
                "DOCLENS_PACKS": "spring-boot-3.5.16,spring-boot-4.0.9,spring-boot-4.1.2",
                "DOCLENS_SEARCH_MODE": "hybrid",
                "DOCLENS_MODEL_DIR": "/m",
                "ORT_DISABLE_TELEMETRY": "1",
            },
        )
        settings = json.loads(files[RUN_DIR / "project" / ".claude" / "settings.json"])
        self.assertEqual(
            settings["permissions"]["deny"],
            [
                "Read(~/**)",
                "Read(//Users/Shared/doclens-eval/sealed/**)",
                "Read(//private/tmp/**)",
                "Read(//tmp/**)",
                f"Read(/{RUN_DIR / 'out'}/**)",
            ],
        )
        command = settings["hooks"]["PreToolUse"][0]["hooks"][0]["command"]
        self.assertEqual(settings["hooks"]["PreToolUse"][0]["matcher"], "WebSearch|WebFetch|mcp__doclens__.*")
        self.assertEqual(settings["hooks"]["PostToolUse"][0]["hooks"][0]["command"], command)
        for part in [
            "DOCLENS_EVAL_MAX_SEARCHES=0",
            "DOCLENS_EVAL_MAX_FETCHES=2",
            "DOCLENS_EVAL_MAX_DOCLENS_CALLS=8",
            "DOCLENS_EVAL_MAX_DOCLENS_TOKENS=32000",
            "raw.githubusercontent.com/spring-projects/spring-boot/v3.5.16/",
            "github.com/spring-projects/spring-boot/blob/v4.1.2/",
        ]:
            self.assertIn(part, command)
        self.assertIn(RUN_DIR / "project" / ".claude" / "hooks" / "cap_web_calls.py", files)
        self.assertEqual(
            run_case.caps(args),
            {"WebSearch": 0, "WebFetch": 2, "DocLensCalls": 8, "DocLensTokens": 32000},
        )

    def test_b_keeps_product_caps_and_the_412_tag(self):
        args = arm_args("B")
        files = run_case.prepare("B", args, RUN_DIR)
        env = json.loads(files[RUN_DIR / "out" / "mcp.json"])["mcpServers"]["doclens"]["env"]
        self.assertEqual(env["DOCLENS_PACKS"], "spring-boot-4.1.2")
        self.assertEqual(run_case.fetch_prefixes("B", args)[0], "raw.githubusercontent.com/spring-projects/spring-boot/v4.1.2/")
        self.assertEqual(len(run_case.fetch_prefixes("B", args)), 2)
        self.assertEqual(run_case.caps(args)["DocLensCalls"], 6)
        self.assertEqual(args.runs_root, run_case.GATE_ROOT / "active")

    def test_arms_refuse_missing_settings_and_runs_outside_the_gate_root(self):
        for argv in [
            ["--case", "Bp", "--question", "q", *ARM_OPTIONS],
            ["--case", "B", "--question", "q", "--jar", "/x/mcp.jar", "--dry-run"],
            ["--case", "B", "--question", "q", *ARM_OPTIONS, "--runs-root", "/private/tmp/doclens-eval/runs"],
            ["--case", "B", "--question", "q", *ARM_OPTIONS, "--runs-root", "/Users/Shared/doclens-eval/sealed/x"],
        ]:
            with self.subTest(argv=argv), self.assertRaises(SystemExit):
                run_case.parse_args(argv)

    def test_gate_skills_stay_as_measured(self):
        for case, expected in FROZEN_SKILLS.items():
            with self.subTest(case=case):
                self.assertEqual(run_case.sha256(run_case.ARMS[case]["skill_dir"] / "SKILL.md"), expected)
        b = (run_case.ARMS["B"]["skill_dir"] / "SKILL.md").read_text()
        b_prime = (run_case.ARMS["Bp"]["skill_dir"] / "SKILL.md").read_text()
        self.assertIn("- Web caps per question: no `WebSearch`", b)
        self.assertNotIn("docs.spring.io/spring-boot/<version>", b)
        self.assertIn("## Version pairs", b_prime)
        self.assertIn("at most 8 calls", b_prime)
        self.assertIn("<c>/8 capped calls, <t>/32000", b_prime)

    def test_child_environment_turns_the_auto_updater_off(self):
        config = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, config)
        with mock.patch.dict(os.environ, {"CLAUDE_CONFIG_DIR": str(config)}):
            os.environ.pop("ANTHROPIC_API_KEY", None)
            env = run_case.child_env()
        self.assertEqual(env["DISABLE_AUTOUPDATER"], "1")

    def test_batch_passes_the_version_pair(self):
        question = {"question_id": "V01", "user_input": "q", "project_version": "4.1.2", "version_pair": {"from": "3.5.16", "to": "4.1.2"}}
        entry = {"run_id": "V01-cBp-r1", "case": "Bp", "repetition": 1}
        args = run_batch.run_case_args(question, entry, RUN_DIR.parent, [])
        self.assertEqual(args[args.index("--version-pair") + 1], "3.5.16,4.1.2")


class FallbackTests(unittest.TestCase):
    def test_search_fallbacks_and_fetch_urls_are_recorded(self):
        folder = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder)
        hybrid = {"results": [], "retrieval": None}
        fallback = {"results": [], "retrieval": {"requested": "hybrid", "used": "bm25", "reason": "MODEL_MISMATCH"}}
        silent = {"results": [], "retrieval": {"requested": "hybrid", "used": "bm25"}}
        uses = [
            {"type": "tool_use", "id": f"s{i}", "name": "mcp__doclens__search_docs", "input": {}} for i in range(3)
        ] + [{"type": "tool_use", "id": "f1", "name": "WebFetch", "input": {"url": "https://example.test/x"}}]
        results = [
            {"type": "tool_result", "tool_use_id": f"s{i}", "content": [{"type": "text", "text": json.dumps(body)}]}
            for i, body in enumerate([hybrid, fallback, silent])
        ] + [{"type": "tool_result", "tool_use_id": "f1", "is_error": True, "content": "Request failed with status code 404"}]
        events = [
            {"type": "system", "subtype": "init", "model": "m", "tools": [], "mcp_servers": []},
            {"type": "assistant", "message": {"content": uses}},
            {"type": "user", "message": {"content": results}},
            {"type": "result", "subtype": "success", "is_error": False, "result": "answer"},
        ]
        stream = folder / "stream.jsonl"
        stream.write_text("".join(json.dumps(event) + "\n" for event in events))

        record = summarize(stream)

        self.assertEqual(record["fallbacks"], {"MODEL_MISMATCH": 1, "USED_bm25": 1})
        by_id = {call["id"]: call for call in record["tool_calls"]}
        self.assertEqual(by_id["f1"]["url"], "https://example.test/x")
        self.assertEqual(by_id["f1"]["error_text"], "Request failed with status code 404")


class HookProcessTests(unittest.TestCase):
    def test_hook_runs_standalone_from_the_run_project(self):
        folder = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, folder)
        hook = folder / "cap_web_calls.py"
        shutil.copy(run_case.HOOK, hook)
        event = {"session_id": "s", "hook_event_name": "PreToolUse", "tool_name": "WebSearch", "tool_input": {}}
        env = {"DOCLENS_EVAL_CAP_DIR": str(folder / "state"), "DOCLENS_EVAL_MAX_SEARCHES": "0", "DOCLENS_EVAL_MAX_FETCHES": "2"}
        done = subprocess.run([sys.executable, "-I", str(hook)], input=json.dumps(event), env=env, capture_output=True, text=True)
        self.assertEqual(json.loads(done.stdout)["hookSpecificOutput"]["permissionDecision"], "deny")


if __name__ == "__main__":
    unittest.main()
