"""Checks for tools/third_party_notices.py on a small fake bootJar. Stdlib only."""

import io
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import third_party_notices as notices  # noqa: E402


def jar_bytes(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as jar:
        for name, data in entries.items():
            jar.writestr(name, data)
    return buffer.getvalue()


class ThirdPartyNoticesTest(unittest.TestCase):

    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        (self.root / "LICENSE").write_text("apache text\n")
        self.boot_jar = self.root / "app.jar"
        self.boot_jar.write_bytes(jar_bytes({
            "META-INF/LICENSE": "x",
            "META-INF/NOTICE": "x",
            "org/springframework/boot/loader/Launcher.class": "x",
            "BOOT-INF/lib/a-1.0.jar": jar_bytes({
                "META-INF/LICENSE.txt": "apache text\n",
                "META-INF/NOTICE": "a notice ```\n",
                "a/LicenseManager.class": "x",
            }),
            "BOOT-INF/lib/b-2.0.jar": jar_bytes({"b/B.class": "x"}),
            "BOOT-INF/lib/own-0.4.0.jar": jar_bytes({"own/O.class": "x"}),
        }))
        self.poms = {
            "g:a:1.0": [("Apache-2.0", "https://www.apache.org/licenses/LICENSE-2.0")],
            "g:b:2.0": [("MIT", "https://opensource.org/licenses/mit")],
            "g:c:3.0": [("GPL-3.0-only", "")],
        }
        self.overrides = [
            ["own", "own", "-", "Apache-2.0", "-", "-"],
            ["library", "g:x:9", "-", "-", "-", "-"],
            ["component", "-", "loader classes", "Apache-2.0", "-", "-"],
            ["component", "g:b:2.0", "native part", "GPL-3.0-or-later WITH GCC-exception-3.1", "-", "-"],
        ]

    def test_problems_list_missing_texts_stale_rows_and_jar_files(self):
        model = notices.build(self.boot_jar, self.poms, self.overrides, self.root)
        problems = {(kind, item) for kind, item, _ in model["problems"]}
        self.assertEqual(
            {
                ("no license text", "g:b:2.0"),
                ("stale override", "g:x:9"),
                ("not in allow list", "native part (g:b:2.0)"),
            },
            problems,
        )
        self.assertEqual(["own"], model["own"])
        self.assertEqual(["META-INF/THIRD_PARTY_NOTICES.md"], model["meta_inf_missing"])
        self.assertEqual(["g:a:1.0", "g:b:2.0"], [library["coordinate"] for library in model["libraries"]])

    def test_render_dedupes_texts_and_keeps_fences_intact(self):
        model = notices.build(self.boot_jar, self.poms, self.overrides, self.root)
        text = notices.render(model)
        self.assertIn("| `g:a` | 1.0 | Apache-2.0 | https://www.apache.org/licenses/LICENSE-2.0 | [T1](#t1), [T2](#t2) |", text)
        self.assertEqual(1, text.count("\napache text\n"))
        self.assertIn("````\na notice ```\n````", text)
        self.assertEqual(text, notices.render(notices.build(self.boot_jar, self.poms, self.overrides, self.root)))

    def test_committed_file_compared_only_when_given(self):
        model = notices.build(self.boot_jar, self.poms, self.overrides, self.root)
        generated = notices.render(model)
        committed = self.root / "THIRD_PARTY_NOTICES.md"
        committed.write_text(generated)
        text, _ = notices.report(model, None, generated)
        self.assertIn("not compared", text)
        text, _ = notices.report(model, committed, generated)
        self.assertIn("same as the generated file", text)
        committed.write_text("old\n")
        _, problems = notices.report(model, committed, generated)
        self.assertIn("stale committed file", [kind for kind, _, _ in problems])

    def test_allow_list_takes_one_choice_and_every_and_part(self):
        self.assertTrue(notices.allowed(["GPL-2.0-only", "EPL-2.0"]))
        self.assertTrue(notices.allowed(["MIT AND BSD-3-Clause"]))
        self.assertFalse(notices.allowed(["MIT AND GPL-3.0-only"]))
        self.assertFalse(notices.allowed([]))

    def test_scan_counts_libraries_without_license_files(self):
        text, without = notices.scan(self.boot_jar)
        self.assertEqual(["b-2.0.jar", "own-0.4.0.jar"], without)
        self.assertIn("`META-INF/LICENSE.txt`, `META-INF/NOTICE`", text)


if __name__ == "__main__":
    unittest.main()
