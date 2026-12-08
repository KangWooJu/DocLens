"""Self-check for the bench analysis helpers: stage log pairing, order-statistic CI, Spearman."""
import unittest

from bench import describe, iso, ms_between, order_ci, parse_stages, spearman, unstaged_ms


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


if __name__ == "__main__":
    unittest.main()
