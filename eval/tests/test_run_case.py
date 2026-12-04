import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import run_case  # noqa: E402

RUN_DIR = Path("/nonexistent-runs/r1")


class RunCaseTests(unittest.TestCase):
    def test_case_2_command_and_hook_settings(self):
        args = run_case.parse_args(["--case", "2", "--question", "How do I change the port?", "--max-searches", "4"])

        cmd = run_case.command("2", args, RUN_DIR)
        files = run_case.prepare("2", args, RUN_DIR)

        self.assertEqual(cmd[1:3], ["-p", "/web-research How do I change the port?"])
        for flag in ["--strict-mcp-config", "--no-session-persistence", "--verbose"]:
            self.assertIn(flag, cmd)
        self.assertEqual(cmd[cmd.index("--setting-sources") + 1], "project")
        self.assertEqual(cmd[cmd.index("--permission-mode") + 1], "dontAsk")
        self.assertEqual(cmd[cmd.index("--model") + 1], "claude-sonnet-5-5")
        self.assertNotIn("--mcp-config", cmd)
        settings = json.loads(files[RUN_DIR / "project" / ".claude" / "settings.json"])
        hook = settings["hooks"]["PreToolUse"][0]
        self.assertEqual(hook["matcher"], "WebSearch|WebFetch")
        self.assertIn("DOCLENS_EVAL_MAX_SEARCHES=4", hook["hooks"][0]["command"])
        self.assertIn(RUN_DIR / "project" / ".claude" / "skills" / "web-research" / "SKILL.md", files)

    def test_every_case_gets_the_final_answer_guard(self):
        for case in ["1", "2", "3"]:
            args = run_case.parse_args(["--case", case, "--question", "q", "--jar", "/x/mcp.jar", "--dry-run"])

            files = run_case.prepare(case, args, RUN_DIR)
            settings = json.loads(files[RUN_DIR / "project" / ".claude" / "settings.json"])

            command = settings["hooks"]["Stop"][0]["hooks"][0]["command"]
            self.assertIn("DOCLENS_EVAL_GUARD_MIN_CHARS=400", command)
            self.assertIn("DOCLENS_EVAL_GUARD_MAX_BLOCKS=1", command)
            self.assertIn(RUN_DIR / "project" / ".claude" / "hooks" / "final_answer_guard.py", files)
            self.assertEqual("PreToolUse" in settings["hooks"], case == "2")

    def test_case_1_without_the_guard_has_no_hook(self):
        args = run_case.parse_args(["--case", "1", "--question", "q", "--no-final-answer-guard"])

        files = run_case.prepare("1", args, RUN_DIR)
        settings = json.loads(files[RUN_DIR / "project" / ".claude" / "settings.json"])

        self.assertNotIn("hooks", settings)
        self.assertNotIn(RUN_DIR / "project" / ".claude" / "hooks" / "final_answer_guard.py", files)

    def test_dependencies_are_written_into_the_build_file(self):
        args = run_case.parse_args(
            ["--case", "1", "--question", "q", "--dependency", "spring-boot-starter-actuator"]
        )

        build = run_case.prepare("1", args, RUN_DIR)[RUN_DIR / "project" / "build.gradle.kts"]

        self.assertIn('id("org.springframework.boot") version "4.1.2"', build)
        self.assertIn('implementation("org.springframework.boot:spring-boot-starter-actuator")', build)

    def test_boot_version_none_writes_no_build_file(self):
        args = run_case.parse_args(["--case", "1", "--question", "q", "--boot-version", "none"])

        files = run_case.prepare("1", args, RUN_DIR)

        self.assertNotIn(RUN_DIR / "project" / "build.gradle.kts", files)

    def test_case_3_mcp_config_carries_names_only(self):
        args = run_case.parse_args(
            ["--case", "3", "--question", "q", "--jar", "/x/mcp.jar", "--doclens-s3-profile", "doclens-mcp"]
            + ["--dry-run"]
        )

        mcp = json.loads(run_case.prepare("3", args, RUN_DIR)[RUN_DIR / "out" / "mcp.json"])["mcpServers"]["doclens"]

        self.assertEqual(mcp["args"], ["-jar", "/x/mcp.jar"])
        self.assertEqual(mcp["env"]["DOCLENS_S3_PROFILE"], "doclens-mcp")
        self.assertIn("/spring-research q", run_case.command("3", args, RUN_DIR))

    def test_run_dir_under_home_is_refused(self):
        with self.assertRaises(SystemExit):
            run_case.check_run_dir(Path.home() / "doclens-eval-run")


if __name__ == "__main__":
    unittest.main()
