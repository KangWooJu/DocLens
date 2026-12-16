import json
import os
import shutil
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import check_arm  # noqa: E402

# Fake DocLens server: get_status and search_docs answers from the FAKE_STATE JSON in its environment
FAKE_SERVER = """
import json, os, sys
state = json.loads(os.environ["FAKE_STATE"])
for line in sys.stdin:
    message = json.loads(line)
    if "id" not in message:
        continue
    if message["method"] == "initialize":
        result = {"protocolVersion": "2025-06-18"}
    else:
        name = message["params"]["name"]
        if name == "get_status":
            result = {"structuredContent": {"results": [{"attributes": state["status"]}]}}
        else:
            arguments = message["params"]["arguments"]
            if arguments["maxContextTokens"] < state["min_budget"]:
                result = {"structuredContent": {"status": "ERROR", "code": "BUDGET_TOO_SMALL", "minBudget": state["min_budget"]}}
            else:
                result = {"structuredContent": state["search"][arguments["exactVersion"]]}
    print(json.dumps({"jsonrpc": "2.0", "id": message["id"], "result": result}), flush=True)
"""

KEY = "sha256:model"
BUILDS = [
    {"packId": "spring-boot-3.5.16", "buildId": "b1", "checksum": "sha256:aa", "exactVersion": "3.5.16"},
    {"packId": "spring-boot-4.1.2", "buildId": "b2", "checksum": "sha256:bb", "exactVersion": "4.1.2"},
]
HYBRID = {"results": [{"id": 1}], "retrieval": {"requested": "hybrid", "used": "hybrid"}}


def state(**change):
    value = {
        "status": {
            "readiness": "READY",
            "installedBuilds": [build | {"publicationSequence": None} for build in BUILDS],
            "search": {
                "modeRequested": "hybrid",
                "modelKey": KEY,
                "packs": [{"buildId": b["buildId"], "modeEffective": "hybrid", "modelKey": KEY} for b in BUILDS],
            },
        },
        "search": {"3.5.16": HYBRID, "4.1.2": HYBRID},
        "min_budget": 2763,
    }
    return value | change


class CheckArmTests(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.dir)
        (self.dir / "fake_doclens.py").write_text(FAKE_SERVER)
        self.model_dir = self.dir / "model"
        self.model_dir.mkdir()
        (self.model_dir / "config.json").write_bytes(b"{}")
        (self.model_dir / "onnx").mkdir()
        (self.model_dir / "onnx" / "model.onnx").write_bytes(b"weights")
        config = self.dir / "config"
        config.mkdir()
        patch = mock.patch.dict(os.environ, {"CLAUDE_CONFIG_DIR": str(config)})
        patch.start()
        self.addCleanup(patch.stop)
        os.environ.pop("ANTHROPIC_API_KEY", None)
        self.args = check_arm.parse_args(
            ["check", "--case", "Bp", "--freeze", "f.json", "--jar", "/x.jar", "--doclens-cache", "/c"]
            + ["--doclens-model-dir", str(self.model_dir)]
        )
        self.freeze = {
            "packs": BUILDS,
            "model_key": KEY,
            "model_files": check_arm.model_files(self.model_dir),
            "model": "claude-sonnet-5-5",
            "claude_version": "2.1.400 (Claude Code)",
        }

    def run_check(self, fake_state, freeze=None):
        def server(args):
            env = {**os.environ, "FAKE_STATE": json.dumps(fake_state)}
            client = check_arm.McpClient([sys.executable, str(self.dir / "fake_doclens.py")], env)
            return client, check_arm.run_case.mcp_config(args)["mcpServers"]["doclens"]["env"]

        with mock.patch.object(check_arm, "server", server), mock.patch.object(
            check_arm, "claude_version", lambda args, env: "2.1.400 (Claude Code)"
        ):
            return check_arm.check(self.args, freeze or self.freeze)

    def test_matching_arm_passes(self):
        results, failed = self.run_check(state())
        self.assertEqual(failed, [])
        self.assertTrue(results["1_packs"] and results["2_vectors"] and results["3_environment"])
        self.assertTrue(results["4_probe_search"] and results["7_versions"])

    def test_each_check_fails_on_its_own_problem(self):
        other_build = state()
        other_build["status"]["installedBuilds"][0]["buildId"] = "b9"
        self.assertIn("1_packs", self.run_check(other_build)[1])

        no_vectors = state()
        no_vectors["status"]["search"]["packs"][0] |= {"modeEffective": "bm25", "reason": "PACK_HAS_NO_VECTORS"}
        self.assertIn("2_vectors", self.run_check(no_vectors)[1])

        self.assertIn("3_environment", self.run_check(state(), self.freeze | {"model_files": {"config.json": "0"}})[1])

        fallback = {"results": [{"id": 1}], "retrieval": {"requested": "hybrid", "used": "bm25", "reason": "MODEL_UNAVAILABLE"}}
        results, failed = self.run_check(state(search={"3.5.16": HYBRID, "4.1.2": fallback}))
        self.assertIn("4_probe_search", failed)
        self.assertEqual(results["4_fallbacks"], {"spring-boot-4.1.2": "MODEL_UNAVAILABLE"})

        self.assertIn("7_versions", self.run_check(state(), self.freeze | {"model": "claude-opus-5-5"})[1])

    def test_model_files_include_subfolders(self):
        self.assertEqual(sorted(self.freeze["model_files"]), ["config.json", "onnx/model.onnx"])
        (self.model_dir / "onnx" / "model.onnx").write_bytes(b"other weights")
        self.assertIn("3_environment", self.run_check(state())[1])

    def test_probe_uses_the_skill_budget(self):
        for case in ("B", "Bp"):
            text = (check_arm.run_case.ARMS[case]["skill_dir"] / "SKILL.md").read_text()
            self.assertIn(f"`maxContextTokens` (default {check_arm.skill_budget(case)})", text)
        self.assertEqual(self.run_check(state())[1], [])
        results, failed = self.run_check(state(min_budget=check_arm.skill_budget("Bp") + 1))
        self.assertIn("4_probe_search", failed)
        self.assertEqual(set(results["4_fallbacks"].values()), {"no results (BUDGET_TOO_SMALL)"})


if __name__ == "__main__":
    unittest.main()
