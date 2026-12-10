"""Checks for tools/third_party_notices.py on a small fake bootJar. Stdlib only."""

import hashlib
import io
import sys
import tarfile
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
            "BOOT-INF/lib/b-2.0.jar": jar_bytes({"b/B.class": "x", "native/win/libgcc_s_seh-1.dll": "x"}),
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
            ["component", "-", "loader classes", "Apache-2.0", "-", "-", "-"],
            ["component", "g:b:2.0", "native part", "GPL-3.0-or-later WITH GCC-exception-3.1", "-", "-", "-"],
        ]

    def test_problems_list_missing_texts_stale_rows_and_jar_files(self):
        model = notices.build(self.boot_jar, self.poms, self.overrides, self.root)
        problems = {(kind, item) for kind, item, _ in model["problems"]}
        self.assertEqual(
            {
                ("no license text", "g:b:2.0"),
                ("stale override", "g:x:9"),
                ("not in allow list", "native part (g:b:2.0)"),
                ("dll list", "g:b:2.0"),
            },
            problems,
        )
        self.assertEqual(["own"], model["own"])
        self.assertEqual(["META-INF/THIRD_PARTY_NOTICES.md"], model["meta_inf_missing"])
        self.assertEqual(["g:a:1.0", "g:b:2.0"], [library["coordinate"] for library in model["libraries"]])

    def test_own_module_with_prerelease_version_is_recognized(self):
        self.boot_jar.write_bytes(jar_bytes({
            "BOOT-INF/lib/a-1.0.jar": jar_bytes({"META-INF/LICENSE.txt": "apache text\n"}),
            "BOOT-INF/lib/own-0.5.0-rc.1.jar": jar_bytes({"own/O.class": "x"}),
        }))
        model = notices.build(self.boot_jar, self.poms, self.overrides, self.root)
        self.assertEqual(["own"], model["own"])
        self.assertNotIn("unknown library", {kind for kind, _, _ in model["problems"]})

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

    def test_gcc_exception_passes_only_for_listed_allowed_files_in_the_jar(self):
        def problems(files):
            self.overrides[3][6] = files
            model = notices.build(self.boot_jar, self.poms, self.overrides, self.root)
            return {(kind, item) for kind, item, _ in model["problems"]} - {("no license text", "g:b:2.0"), ("stale override", "g:x:9")}

        self.assertEqual(set(), problems("native/win/libgcc_s_seh-1.dll"))
        self.assertEqual(
            {("stale override", "native part (g:b:2.0)"), ("not in allow list", "native part (g:b:2.0)"), ("dll list", "g:b:2.0")},
            problems("native/win/libgcc_s_seh-1.dll,native/win/libstdc++-6.dll"),
        )
        self.overrides[3][3] = "GPL-3.0-only"
        self.assertEqual({("not in allow list", "native part (g:b:2.0)")}, problems("native/win/libgcc_s_seh-1.dll"))

    def test_scan_counts_libraries_without_license_files(self):
        text, without = notices.scan(self.boot_jar)
        self.assertEqual(["b-2.0.jar", "own-0.4.0.jar"], without)
        self.assertIn("`META-INF/LICENSE.txt`, `META-INF/NOTICE`", text)


def runtime_tar(path, release, legal=("java.base",), top=("bin", "conf", "legal", "lib", "release")):
    with tarfile.open(path, "w:gz") as archive:
        def add(name, data=None):
            info = tarfile.TarInfo("./" + name)
            if data is None:
                info.type = tarfile.DIRTYPE
                archive.addfile(info)
            else:
                info.size = len(data)
                archive.addfile(info, io.BytesIO(data))
        for name in top:
            if name != "release":
                add(name)
        add("bin/java", b"x")
        for module in legal:
            add(f"legal/{module}")
        add("legal/java.base/LICENSE", b"gpl")
        add("release", release.encode())


class RuntimeReportTest(unittest.TestCase):

    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.source = self.dir / "OpenJDK21U-jdk-sources_21.0.13.1_2.tar.gz"
        self.source.write_bytes(b"source")
        digest = hashlib.sha256(b"source").hexdigest()
        (self.dir / (self.source.name + ".sha256.txt")).write_text(f"{digest}  {self.source.name}\n")
        (self.dir / (self.source.name + ".sig")).write_bytes(b"sig")
        self.values = {
            "Eclipse Temurin build": "21.0.13.1+2",
            "Source archive": self.source.name,
            "Source archive SHA-256": digest,
        }
        self.release = (
            'IMPLEMENTOR="Eclipse Adoptium"\nJAVA_RUNTIME_VERSION="21.0.13.1+2-LTS"\n'
            'JAVA_VERSION="21.0.13.1"\nMODULES="java.base java.sql"\n'
        )
        self.tars = []
        for platform in ("osx-aarch64", "linux-x64", "linux-aarch64"):
            path = self.dir / f"doclens-runtime-0.5.0-{platform}.tar.gz"
            runtime_tar(path, self.release, legal=("java.base", "java.sql"))
            self.tars.append(path)

    def test_matching_archives_pass_and_report_sizes(self):
        text, problems = notices.runtime_report(self.values, self.source, self.tars)
        self.assertEqual([], problems)
        self.assertIn("| `doclens-runtime-0.5.0-linux-x64.tar.gz` |", text)
        self.assertIn("java.base java.sql", text)

    def test_missing_legal_wrong_version_layout_and_source_are_reported(self):
        runtime_tar(self.tars[0], self.release.replace("21.0.13.1+2-LTS", "21.0.9+10-LTS"), top=("bin", "legal", "lib", "release", "man"))
        self.source.write_bytes(b"changed")
        _, problems = notices.runtime_report(self.values, self.source, self.tars[:2])
        osx = self.tars[0].name
        self.assertEqual(
            [
                ("source archive", self.source.name),
                ("source archive", self.source.name),
                ("layout (C4)", osx),
                ("legal", osx),
                ("release", osx),
                ("runtime archive", "platforms"),
            ],
            [(kind, item) for kind, item, _ in problems],
        )
        self.assertIn("java.sql", problems[3][2])

    def test_runtime_values_reads_the_table(self):
        path = self.dir / "java-runtime.md"
        path.write_text("| Item | Value |\n| --- | --- |\n| Eclipse Temurin build | `21.0.13.1+2` |\n| Platforms | `a`, `b` |\n")
        self.assertEqual({"Eclipse Temurin build": "21.0.13.1+2", "Platforms": "a"}, notices.runtime_values(path))


if __name__ == "__main__":
    unittest.main()
