"""Checks for the pure parts of tools/publish_pack_release.py. Stdlib only, no network and no gh."""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import publish_pack_release as publish  # noqa: E402

HEX = "a" * 64
BUILD = "7f889261-d773-4d86-9df6-76cf42b79010"


def manifest(**changes):
    value = {
        "packId": "spring-boot-4.1.2",
        "publicationSequence": 1,
        "buildId": BUILD,
        "objectKey": f"packs/spring-boot-4.1.2/{BUILD}/{HEX}.pack",
        "checksum": "sha256:" + HEX,
        "sizeBytes": 9826304,
        "embedding": {"modelKey": "sha256:" + "b" * 64, "dimension": 384, "encoding": "float32-le"},
    }
    value.update(changes)
    return value


def source(version, rendered):
    return {
        "project": "spring-boot",
        "exactVersion": version,
        "repository": "https://github.com/spring-projects/spring-boot",
        "tag": "v" + version,
        "commit": "634e6fd6bc2e475d745c0bdceb8e775864f7f2ec",
        "license": "Apache-2.0",
        "noticeTemplate": {"rendered": rendered},
    }


class AssetNameTest(unittest.TestCase):

    def test_maps_manifest_and_pack_keys_like_the_channel_handler(self):
        self.assertEqual("publication-3.json", publish.asset_name("packs/spring-boot-4.1.2/publications/3.json"))
        self.assertEqual(f"{BUILD}.{HEX}.pack", publish.asset_name(f"packs/spring-boot-4.1.2/{BUILD}/{HEX}.pack"))

    def test_rejects_other_keys(self):
        with self.assertRaises(ValueError):
            publish.asset_name("raw/spring-boot/4.1.2/x.txt")


class ManifestTest(unittest.TestCase):

    def test_accepts_vector_manifest_of_the_requested_number(self):
        self.assertEqual([], publish.manifest_problems(manifest(), "spring-boot-4.1.2", 1))

    def test_manifest_embedding_null_is_not_a_problem(self):
        self.assertEqual([], publish.manifest_problems(manifest(embedding=None), "spring-boot-4.1.2", 1))

    def test_vector_pack_is_decided_by_pack_meta(self):
        vector = {"embedding": '{"dimension":384}', "capabilities": '["BM25","SECTIONS","VARIANTS","VECTOR"]'}
        self.assertEqual([], publish.pack_problems(vector))
        self.assertEqual(1, len(publish.pack_problems({"embedding": "null", "capabilities": '["BM25"]'})))
        self.assertEqual(1, len(publish.pack_problems({"capabilities": '["BM25","VECTOR"]'})))

    def test_rejects_other_number_pack_and_checksum(self):
        problems = publish.manifest_problems(manifest(checksum="sha256:" + "c" * 64), "spring-boot-4.1.3", 2)
        self.assertEqual(3, len(problems))


class NumberingTest(unittest.TestCase):

    def test_new_release_starts_at_one(self):
        self.assertEqual(1, publish.next_publication([]))

    def test_next_is_largest_plus_one(self):
        names = ["LICENSE", "NOTICE", "publication-1.json", "publication-2.json", f"{BUILD}.{HEX}.pack",
                 "publication-02.json", "publication-10.json.bak"]
        self.assertEqual(3, publish.next_publication(names))


class LegalFilesTest(unittest.TestCase):

    def test_license_is_the_pinned_text(self):
        self.assertEqual("apache\n", publish.license_text([{"spdx": "Apache-2.0", "text": "apache\n"}], ["apache\n"]))

    def test_license_differing_from_pinned_copy_is_refused(self):
        with self.assertRaises(ValueError):
            publish.license_text([{"spdx": "Apache-2.0", "text": "edited\n"}], ["apache\n"])

    def test_notice_keeps_every_rendered_notice_unchanged_in_order(self):
        first = "Spring Boot 4.1.2\nCopyright (c) 2012-2026 VMware, Inc.\n\nThis product is licensed.\n"
        second = "Spring Boot 4.1.3\nno trailing newline"
        text = publish.notice_text("spring-boot", [source("4.1.2", first), source("4.1.3", second)],
                                   "Converted by DocLens.", "Not affiliated.")
        self.assertIn(first, text)
        self.assertIn(second + "\n", text)
        self.assertLess(text.index(first), text.index(second))
        self.assertIn("commit 634e6fd6bc2e475d745c0bdceb8e775864f7f2ec", text)
        self.assertLess(text.index(second), text.index("Converted by DocLens."))
        self.assertTrue(text.endswith("Not affiliated.\n"))

    def test_notice_adds_pinned_document_copy_terms_after_the_rendered_notice(self):
        terms = "Copies of this document may be made for your own use.\n"
        framework = source("7.1.0", "Spring Framework 7.1.0\nCopyright (c) 2002-2026 Broadcom Inc.\n")
        framework["documentCopyTerms"] = {"path": "framework-docs/modules/ROOT/pages/index.adoc", "text": terms}
        text = publish.notice_text("spring-framework-7.1.0", [framework], "m", "d")
        self.assertIn("Documentation copy terms (framework-docs/modules/ROOT/pages/index.adoc):\n\n" + terms, text)
        self.assertLess(text.index("Broadcom Inc."), text.index(terms))
        self.assertNotIn("Documentation copy terms", publish.notice_text("spring-boot-4.1.2", [source("4.1.2", "n\n")], "m", "d"))

    def test_notice_needs_sources(self):
        with self.assertRaises(ValueError):
            publish.notice_text("spring-boot-4.1.2", [], "m", "d")


if __name__ == "__main__":
    unittest.main()
