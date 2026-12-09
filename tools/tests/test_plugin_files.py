"""The plugin directory is copied alone into the Claude Code plugin cache, so it carries byte-equal LICENSE and NOTICE."""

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


if __name__ == "__main__":
    unittest.main()
