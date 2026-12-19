"""Checks for tools/release_pins.py on placeholder plugin files and a fake Release API. Stdlib only."""

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import release_pins as pins  # noqa: E402

REVISION = "ccc66d3bcd826f577e26b9a4072cc5fe3a7ad6a3"
HF = f"https://huggingface.co/intfloat/multilingual-e5-small/resolve/{REVISION}"
MODEL_SHA = "ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665"
TOKENIZER_SHA = "0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39"
DOWNLOAD = "https://github.com/KangWooJu/DocLens/releases/download"

LOCK = f"""# group   platform      kind   bytes      sha256   url   path (relative to plugin data)
runtime   osx-aarch64   tar    <bytes>    <sha256> {DOWNLOAD}/v0.0.0-unpinned/doclens-runtime-0.0.0-unpinned-osx-aarch64.tar.gz  0.0.0-unpinned/runtime
runtime   linux-x64     tar    <bytes>    <sha256> {DOWNLOAD}/v0.0.0-unpinned/doclens-runtime-0.0.0-unpinned-linux-x64.tar.gz  0.0.0-unpinned/runtime
runtime   linux-aarch64 tar    <bytes>    <sha256> {DOWNLOAD}/v0.0.0-unpinned/doclens-runtime-0.0.0-unpinned-linux-aarch64.tar.gz  0.0.0-unpinned/runtime
runtime   win-x64       local  -          -        -  0.0.0-unpinned/runtime
server    any           file   <bytes>    <sha256> {DOWNLOAD}/v0.0.0-unpinned/mcp-server-0.0.0-unpinned.jar  0.0.0-unpinned/app/mcp-server.jar
model     any           file   470268510  {MODEL_SHA}  {HF}/onnx/model.onnx  cache/models/de8f/onnx/model.onnx
model     any           file   17082730   {TOKENIZER_SHA}  {HF}/tokenizer.json  cache/models/de8f/tokenizer.json
"""

MCP = """{
  "mcpServers": {
    "doclens": {
      "command": "${CLAUDE_PLUGIN_DATA}/0.0.0-unpinned/runtime/bin/java",
      "args": [
        "-jar",
        "${CLAUDE_PLUGIN_DATA}/0.0.0-unpinned/app/mcp-server.jar"
      ],
      "env": {
        "DOCLENS_CACHE": "${CLAUDE_PLUGIN_DATA}/cache",
        "DOCLENS_CHANNEL_URL": "https://github.com/KangWooJu/DocLens/releases/download"
      }
    }
  }
}
"""


def asset_names(version):
    names = [f"doclens-runtime-{version}-{platform}.tar.gz" for platform in pins.RUNTIME_PLATFORMS]
    return names + [f"mcp-server-{version}.jar", "SHA256SUMS"]


def fake_api(version):
    assets = [{"name": name, "size": 100 + index, "digest": "sha256:" + f"{index:x}" * 64} for index, name in enumerate(asset_names(version))]
    return lambda path: {"tag_name": f"v{version}", "assets": assets} if path.endswith(f"/tags/v{version}") else {}


class ReleasePinsTest(unittest.TestCase):

    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        for path, text in {
            pins.PLUGIN_JSON: '{\n  "name": "doclens",\n  "version": "0.0.0-unpinned"\n}\n',
            pins.MCP_JSON: MCP,
            pins.ASSETS_LOCK: LOCK,
            pins.MODEL_CONTRACT: json.dumps({
                "model": "intfloat/multilingual-e5-small",
                "revision": REVISION,
                "files": {"onnx/model.onnx": f"sha256:{MODEL_SHA}", "tokenizer.json": f"sha256:{TOKENIZER_SHA}"},
            }),
        }.items():
            (self.root / path).parent.mkdir(parents=True, exist_ok=True)
            (self.root / path).write_text(text)
        self.urls = []

    def status(self, url):
        self.urls.append(url)
        return 200

    def test_placeholder_files_pass_the_static_checks(self):
        version, rows, problems = pins.check_files(self.root)
        self.assertEqual(("0.0.0-unpinned", 7, []), (version, len(rows), problems))

    def test_pin_writes_release_values_and_keeps_layout(self):
        text, problems = pins.pin(self.root, "v0.5.0-rc.1", fake_api("0.5.0-rc.1"), self.status)
        self.assertEqual([], problems)
        lock = (self.root / pins.ASSETS_LOCK).read_text()
        self.assertIn(f"runtime   linux-x64     tar    101    {'1' * 64} {DOWNLOAD}/v0.5.0-rc.1/doclens-runtime-0.5.0-rc.1-linux-x64.tar.gz  0.5.0-rc.1/runtime\n", lock)
        self.assertIn("runtime   win-x64       local  -          -        -  0.5.0-rc.1/runtime\n", lock)
        self.assertEqual(LOCK.splitlines()[0], lock.splitlines()[0])
        self.assertEqual(LOCK.splitlines()[-1], lock.splitlines()[-1])
        self.assertIn('"version": "0.5.0-rc.1"', (self.root / pins.PLUGIN_JSON).read_text())
        self.assertEqual(MCP.replace("0.0.0-unpinned", "0.5.0-rc.1"), (self.root / pins.MCP_JSON).read_text())
        self.assertEqual(6, len(self.urls))
        self.assertIn("v0.5.0-rc.1", text)

    def test_pin_check_is_a_no_op_without_pinned_changes(self):
        text, problems = pins.pin_check(self.root, ["README.md"], api=None, status=None)
        self.assertEqual([], problems)
        self.assertIn("nothing to check", text)

    def test_pin_check_rejects_placeholders_other_files_and_wrong_digests(self):
        _, problems = pins.pin_check(self.root, [pins.PLUGIN_JSON, "README.md"], api=None, status=None)
        self.assertEqual(["README.md", pins.PLUGIN_JSON], [item for item, _ in problems])
        pins.pin(self.root, "v0.5.0", fake_api("0.5.0"), self.status)
        lock = self.root / pins.ASSETS_LOCK
        lock.write_text(lock.read_text().replace(" 103 ", " 999 "))
        _, problems = pins.pin_check(self.root, [pins.ASSETS_LOCK], fake_api("0.5.0"), lambda url: 404 if "model" in url else 200)
        self.assertEqual(["mcp-server-0.5.0.jar", f"{HF}/onnx/model.onnx"], [item for item, _ in problems])

    def test_pin_check_lets_settings_change_beside_other_files_but_not_the_version(self):
        pins.pin(self.root, "v0.5.0", fake_api("0.5.0"), self.status)
        changed = [pins.PLUGIN_JSON, pins.MCP_JSON, "README.md"]
        text, problems = pins.pin_check(self.root, changed, api=None, status=None)
        self.assertEqual([], problems)
        self.assertIn("must keep v0.5.0", text)
        plugin = self.root / pins.PLUGIN_JSON
        mcp = self.root / pins.MCP_JSON
        plugin.write_text(plugin.read_text().replace("0.5.0", "0.6.0"))
        mcp.write_text(mcp.read_text().replace("0.5.0", "0.6.0"))
        _, problems = pins.pin_check(self.root, changed, api=None, status=None)
        self.assertEqual({pins.ASSETS_LOCK}, {item for item, _ in problems})

    def test_pin_check_passes_the_first_sync_that_adds_placeholders_only(self):
        changed = [*pins.PINNED, "README.md"]
        text, problems = pins.pin_check(self.root, changed, api=None, status=None, added=pins.PINNED)
        self.assertEqual([], problems)
        self.assertIn("first sync", text)
        _, problems = pins.pin_check(self.root, changed, api=None, status=None, added=[pins.PLUGIN_JSON])
        self.assertIn(pins.PLUGIN_JSON, [item for item, _ in problems])
        pins.pin(self.root, "v0.5.0", fake_api("0.5.0"), self.status)
        _, problems = pins.pin_check(self.root, changed, api=None, status=None, added=pins.PINNED)
        self.assertEqual([pins.PLUGIN_JSON], [item for item, _ in problems])

    def test_static_checks_catch_version_drift_and_bad_rows(self):
        mcp = self.root / pins.MCP_JSON
        mcp.write_text(MCP.replace("0.0.0-unpinned/app", "0.4.0/app"))
        lock = self.root / pins.ASSETS_LOCK
        lock.write_text(LOCK.replace("local  -          -        -", "local  1 - -").replace(TOKENIZER_SHA, "0" * 64))
        _, _, problems = pins.check_files(self.root)
        self.assertEqual([pins.MCP_JSON, pins.ASSETS_LOCK, pins.ASSETS_LOCK], [item for item, _ in problems])

    def test_static_checks_catch_a_wrong_start_command_and_channel(self):
        for old, new in (("app/mcp-server.jar", "lib/other.jar"), ("${CLAUDE_PLUGIN_DATA}/0.0.0-unpinned/runtime/bin/java", "java"), ("KangWooJu/DocLens/releases", "other/DocLens/releases")):
            with self.subTest(new=new):
                (self.root / pins.MCP_JSON).write_text(MCP.replace(old, new))
                _, _, problems = pins.check_files(self.root)
                self.assertEqual([pins.MCP_JSON], [item for item, _ in problems])

    def test_report_warns_on_pinned_changes_into_dev_only(self):
        _, problems = pins.report(self.root, [pins.ASSETS_LOCK], "dev", "216-chore-x")
        self.assertEqual(1, len(problems))
        _, problems = pins.report(self.root, [pins.PLUGIN_JSON, pins.MCP_JSON], "dev", "216-chore-x")
        self.assertEqual([], problems)
        _, problems = pins.report(self.root, [pins.ASSETS_LOCK], "dev", "main")
        self.assertEqual([], problems)
        text, problems = pins.report(Path(tempfile.mkdtemp()), [], "dev", "x")
        self.assertIn("No plugin files yet", text)


if __name__ == "__main__":
    unittest.main()
