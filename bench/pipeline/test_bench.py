"""Self-check for the bench helpers: stage log pairing, order-statistic CI, Spearman, project guard, hit rules."""
import hashlib, io, tempfile, time, unittest
from pathlib import Path

from bench import (Follow, check_project, describe, iso, judge, ms_between, order_ci, owned_volumes, parse_stages,
                   read_sums, s3_counts, safe_key, spearman, stage_start, unstaged_ms, version_at_least)


class AnalysisTest(unittest.TestCase):

    def test_stage_lines_pair_by_stage_and_leave_the_killed_stage_open(self):
        lines = [
            "2026-12-07T10:00:00.000000000Z INFO stage=VALIDATE_REQUEST buildId=- start",
            "2026-12-07T10:00:00.010000000Z INFO stage=VALIDATE_REQUEST buildId=- end ms=10 docs=89",
            "2026-12-07T10:00:00.020000000Z INFO stage=PARSE_CHUNK buildId=b1 start",
            "2026-12-07T10:00:03.020000000Z INFO stage=PARSE_CHUNK buildId=b1 end ms=3000 docs=89",
            "2026-12-07T10:00:03.100000000Z INFO stage=PACK_WRITE buildId=b1 start",
            "2026-12-07T10:00:03.150000000Z unrelated line",
        ]
        ends, details, open_ = parse_stages(lines)
        self.assertEqual(ends, {"VALIDATE_REQUEST": 10, "PARSE_CHUNK": 3000})
        self.assertEqual(details["PARSE_CHUNK"], {"docs": "89"})
        self.assertEqual(list(open_), ["PACK_WRITE"])
        self.assertEqual(ms_between(open_["PACK_WRITE"], "2026-12-07T10:00:03.350123456Z"), 250.1)

    def test_unstaged_time_leaves_out_engine_and_embedding_start_up(self):
        ends = {"ENGINE_INIT": 400, "EMBED_INIT": 900, "PARSE_CHUNK": 3000, "EMBED": 5000}
        self.assertEqual(unstaged_ms(8100.0, ends), 100.0)
        self.assertEqual(unstaged_ms(3100.0, {"PARSE_CHUNK": 3000}), 100.0)

    def test_order_statistic_interval_matches_the_binomial_table(self):
        values = list(range(1, 11))
        self.assertEqual(order_ci(values)[:2], (2, 9))
        self.assertAlmostEqual(order_ci(values)[2], 0.9785, places=4)
        self.assertEqual(order_ci(list(range(1, 10)))[:2], (2, 8))
        self.assertEqual(order_ci(list(range(1, 8)))[:2], (1, 7))
        self.assertIsNone(order_ci([1, 2, 3, 4, 5]))

    def test_spearman_and_summary(self):
        self.assertAlmostEqual(spearman([1, 2, 3, 4]), 1.0)
        self.assertAlmostEqual(spearman([4, 3, 2, 1]), -1.0)
        self.assertEqual(describe([3, 1, 2, 4])["median"], 2.5)

    def test_postgres_timestamps_parse(self):
        self.assertEqual(iso("2026-12-07 10:00:00.5+00").isoformat(), "2026-12-07T10:00:00.500000+00:00")


class IsolationTest(unittest.TestCase):

    def test_only_the_dev_project_and_p5det_projects_are_accepted(self):
        self.assertFalse(check_project("doclens"))
        self.assertTrue(check_project("doclens-p5det"))
        self.assertTrue(check_project("doclens-p5det-test"))
        for name in ("doclens-bench", "doclens_p5det", "p5det", "doclens-p5det-x;rm", "doclens-p5det-A", ""):
            with self.assertRaises(ValueError):
                check_project(name)

    def test_volumes_need_both_the_project_label_and_the_name_prefix(self):
        rows = ["doclens-p5det-test_postgres-data\tdoclens-p5det-test",
                "doclens-p5det-test_s3mock-data\tdoclens-p5det-test",
                "doclens_postgres-data\tdoclens",
                "doclens-p5det-test_stray\tdoclens",
                "renamed-volume\tdoclens-p5det-test",
                "no-label-row"]
        self.assertEqual(owned_volumes("doclens-p5det-test", rows),
                         ["doclens-p5det-test_postgres-data", "doclens-p5det-test_s3mock-data"])
        self.assertEqual(owned_volumes("doclens-p5det", rows), [])

    def test_compose_version_floor_for_override(self):
        self.assertTrue(version_at_least("2.24.4"))
        self.assertTrue(version_at_least("v5.7.0"))
        self.assertTrue(version_at_least("2.30.0-desktop.1"))
        self.assertFalse(version_at_least("2.24.3"))
        self.assertFalse(version_at_least("1.29.2"))


class SnapshotTest(unittest.TestCase):

    def test_sums_are_checked_and_keys_cannot_leave_the_folder(self):
        with tempfile.TemporaryDirectory() as d:
            folder = Path(d)
            (folder / "objects/raw").mkdir(parents=True)
            (folder / "objects/raw/a.html").write_bytes(b"a")
            digest = hashlib.sha256(b"a").hexdigest()
            (folder / "SHA256SUMS").write_text(f"{digest}  raw/a.html\n")
            self.assertEqual(read_sums(folder), [[digest, "raw/a.html"]])
            (folder / "objects/raw/a.html").write_bytes(b"b")
            with self.assertRaises(RuntimeError):
                read_sums(folder)
        for key in ("../x", "/etc/passwd", "raw/../../x"):
            with self.assertRaises(ValueError):
                safe_key(key)


class KillPointTest(unittest.TestCase):

    def test_signal_wait_returns_the_line_or_none_at_the_deadline(self):
        follow = Follow(io.StringIO("x stage=PACK_WRITE buildId=b1 start\nx stage=UPLOAD buildId=b1 start\n"))
        self.assertIn("UPLOAD", follow.wait(stage_start("UPLOAD"), timeout=2))
        started = time.monotonic()
        self.assertIsNone(follow.wait(stage_start("MANIFEST"), timeout=0.2))
        self.assertLess(time.monotonic() - started, 2)
        self.assertIsNone(Follow(io.StringIO("stage=UPLOAD buildId=b1 end ms=3\n")).wait(stage_start("UPLOAD"), 0.1))

    def test_object_counts_split_packs_and_publications(self):
        keys = ["packs/p/b1/aa.pack", "packs/p/b2/bb.pack", "packs/p/publications/1.json"]
        self.assertEqual(s3_counts(keys), {"objects": 3, "packs": 2, "publications": 1})

    def test_k2b_hit_needs_sealed_a_fast_kill_no_s3_error_and_no_pack_yet(self):
        hit = {"builds": [{"status": "SEALED"}], "kill_after_signal_ms": 1003.0, "s3_errors": 0,
               "s3_after_kill": {"packs": 0, "publications": 0}}
        self.assertTrue(judge("k2b", hit))
        self.assertFalse(judge("k2b", dict(hit, s3_after_kill={"packs": 1, "publications": 0})))
        self.assertFalse(judge("k2b", dict(hit, kill_after_signal_ms=5001.0)))
        self.assertFalse(judge("k2b", dict(hit, s3_errors=1)))
        self.assertFalse(judge("k2b", {k: v for k, v in hit.items() if k != "kill_after_signal_ms"}))

    def test_k4_hit_needs_succeeded_no_publication_and_the_lock_released_in_time(self):
        hit = {"builds": [{"status": "SUCCEEDED"}], "kill_after_signal_ms": 1001.0, "s3_errors": 0,
               "s3_after_kill": {"packs": 1, "publications": 0}, "lock_held_ms": 900.0}
        self.assertTrue(judge("k4", hit))
        self.assertFalse(judge("k4", dict(hit, builds=[{"status": "SEALED"}])))
        self.assertFalse(judge("k4", dict(hit, s3_after_kill={"packs": 1, "publications": 1})))
        self.assertFalse(judge("k4", dict(hit, lock_held_ms=8000.0)))

    def test_k3_and_k3w_share_the_landing_rule(self):
        hit = {"builds": [{"status": "SEALED"}], "s3_pack": ["packs/p/b1/aa.pack"], "blocked_by_lock": 1,
               "canceling_statement": 0}
        self.assertTrue(judge("k3", hit))
        self.assertTrue(judge("k3w", hit))
        self.assertFalse(judge("k3w", dict(hit, canceling_statement=1)))


if __name__ == "__main__":
    unittest.main()
