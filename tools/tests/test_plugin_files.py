"""The plugin directory is copied alone into the Claude Code plugin cache, so it carries byte-equal LICENSE and NOTICE."""

import json
import os
import re
import sys
import unittest
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))

import mcp_smoke  # noqa: E402


class PluginFilesTests(unittest.TestCase):
    def test_license_and_notice_match_the_root_files(self):
        for name in ("LICENSE", "NOTICE"):
            with self.subTest(name=name):
                self.assertEqual(
                    (ROOT / name).read_bytes(),
                    (ROOT / "plugin" / name).read_bytes(),
                    f"copy {name} to plugin/{name}",
                )

    def test_notice_carries_the_rendered_notice_of_every_pinned_source_version(self):
        notice = (ROOT / "NOTICE").read_text(encoding="utf-8")
        headers = []

        for source in sorted((ROOT / "pipeline/src/main/resources/legal").glob("*/source.json")):
            pinned = json.loads(source.read_text(encoding="utf-8"))
            version = pinned["exactVersion"]
            template = (source.parent / "NOTICE.txt").read_text(encoding="utf-8")
            rendered = template.replace("${version}", version).replace("${license}", "Apache License, Version 2.0")
            if "copyrightYear" in pinned:
                rendered = rendered.replace("${copyright}", pinned["copyrightYear"])

            with self.subTest(project=pinned["project"], version=version):
                # Versions with the same NOTICE text share one copy below their header lines
                name = {"spring-boot": "Spring Boot", "spring-framework": "Spring Framework"}[pinned["project"]]
                header = f"{name} {version} (tag {pinned['tag']}, commit {pinned['commit']}):"
                headers.append(header)
                self.assertRegex(
                    notice,
                    r"(?m)^"
                    + re.escape(header)
                    + r"\n(?:Spring \w+ \S+ \(tag \S+, commit \w{40}\):\n)*\n"
                    + re.escape(rendered.rstrip("\n"))
                    + r"\n(?:\n|\Z)",
                )
                if "documentCopyTerms" in pinned:
                    self.assertIn((source.parent / "COPY-TERMS.txt").read_text(encoding="utf-8"), notice)

        self.assertEqual(sorted(headers), sorted(re.findall(r"^Spring .+ \(tag .+\):$", notice, re.M)))

    def test_server_settings_resolve_without_a_user_choice(self):
        with mock.patch.dict(os.environ, {"CLAUDE_PLUGIN_DATA": "/data", "CLAUDE_PLUGIN_ROOT": "/root"}):
            command, env = mcp_smoke.from_mcp_json(ROOT / "plugin/.mcp.json")

        raw = json.loads((ROOT / "plugin/.mcp.json").read_text(encoding="utf-8"))
        self.assertEqual("${user_config.packs}", raw["mcpServers"]["doclens"]["env"]["DOCLENS_PACKS"])
        self.assertEqual("spring-boot-4.1.2", env["DOCLENS_PACKS"])
        self.assertNotIn("${", " ".join([*command, *env.values()]))


if __name__ == "__main__":
    unittest.main()
