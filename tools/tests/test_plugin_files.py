"""The plugin directory is copied alone into the Claude Code plugin cache, so it carries byte-equal LICENSE and NOTICE."""

import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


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

        for source in sorted((ROOT / "pipeline/src/main/resources/legal").glob("*/source.json")):
            pinned = json.loads(source.read_text(encoding="utf-8"))
            version = pinned["exactVersion"]
            template = (source.parent / "NOTICE.txt").read_text(encoding="utf-8")
            rendered = template.replace("${version}", version).replace("${license}", "Apache License, Version 2.0")
            if "copyrightYear" in pinned:
                rendered = rendered.replace("${copyright}", pinned["copyrightYear"])

            with self.subTest(project=pinned["project"], version=version):
                # Versions with the same NOTICE text share one copy below their header lines
                header = re.escape(f"(tag {pinned['tag']}, commit {pinned['commit']}):\n")
                self.assertRegex(notice, header + r"(?:Spring \w+ \S+ \(tag \S+, commit \w{40}\):\n)*\n" + re.escape(rendered) + "\n")
                if "documentCopyTerms" in pinned:
                    self.assertIn((source.parent / "COPY-TERMS.txt").read_text(encoding="utf-8"), notice)


if __name__ == "__main__":
    unittest.main()
