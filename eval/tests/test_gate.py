import copy
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import gate  # noqa: E402

MAIN = {"from": "3.5.16", "to": "4.1.2"}
OLD = {"from": "3.4.13", "to": "3.5.16"}


def item(question_id, metadata_only, project_version="4.1.2", pair=MAIN):
    return {"question_id": question_id, "metadata_only": metadata_only, "project_version": project_version, "version_pair": pair}


def synthetic_groups():
    """41 synthetic groups shaped like the tuning set: strata 5, 2, 10, 6, 11, 3 plus 4 fixed dev groups"""
    shapes = [
        (5, [True, False], "4.1.2"),
        (2, [True, False], "3.5.16"),
        (10, [False], "4.1.2"),
        (6, [False], "3.5.16"),
        (11, [True], "4.1.2"),
        (3, [True], "3.5.16"),
    ]
    groups, number = [], 0
    for count, kinds, version in shapes:
        for _ in range(count):
            number += 1
            family = f"S{number:02d}"
            groups.append(
                {"family_id": family, "items": [item(f"{family}-{i}", mo, version) for i, mo in enumerate(kinds)]}
            )
    for index in range(4):
        family = f"S{90 + index}"
        groups.append({"family_id": family, "items": [item(f"{family}-0", True, "3.5.16", OLD)]})
    return groups


class SplitTests(unittest.TestCase):
    def test_six_strata_sizes_and_fixed_dev_groups(self):
        groups = synthetic_groups()
        record = gate.split(groups)
        self.assertEqual((len(record["confirm"]), len(record["dev"])), (19, 22))
        self.assertEqual((record["confirm_t_groups"], record["confirm_mo_groups"]), (12, 11))
        self.assertTrue({"S90", "S91", "S92", "S93"} <= set(record["dev"]))
        self.assertEqual(record["seed"], gate.SPLIT_SEED)

    def test_same_seed_gives_the_same_list_sha256(self):
        first, second = gate.split(synthetic_groups()), gate.split(list(reversed(synthetic_groups())))
        self.assertEqual(first["confirm_sha256"], second["confirm_sha256"])
        self.assertEqual(gate.split_text(first), gate.split_text(second))

    def test_seed_moves_on_until_the_minimums_hold(self):
        groups = synthetic_groups()
        # 10 non-metadata-only groups only: the confirm half can never reach 10 G1-T groups at the first seeds
        sparse = [group for group in groups if gate.has_mo_items(group) or group["family_id"] in {"S08", "S09"}]
        with self.assertRaises(ValueError):
            gate.split(sparse, tries=3)
        calls = []
        original = gate.minimums

        def counting(confirm, groups):
            calls.append(1)
            return (9, 11) if len(calls) == 1 else original(confirm, groups)

        gate.minimums = counting
        try:
            record = gate.split(groups)
        finally:
            gate.minimums = original
        self.assertEqual((record["seed"], record["tries"]), (gate.SPLIT_SEED + 1, 2))

    def test_relabeling_keeps_the_list_and_rechecks_the_minimums(self):
        groups = synthetic_groups()
        record = gate.split(groups)
        relabeled = copy.deepcopy(groups)
        for group in relabeled:
            if group["family_id"] in record["confirm"]:
                for entry in group["items"]:
                    entry["metadata_only"] = True
        self.assertEqual(gate.list_sha256(record["confirm"]), record["confirm_sha256"])
        self.assertEqual(gate.minimums(record["confirm"], relabeled), (0, 19))


class StatisticsTests(unittest.TestCase):
    def test_t_quantiles_and_mde(self):
        self.assertAlmostEqual(gate.t_quantile(0.975, 36), 2.0281, places=3)
        self.assertAlmostEqual(gate.t_quantile(0.975, 11), 2.2010, places=3)
        self.assertAlmostEqual(gate.mde(0.30), 0.142, places=3)
        self.assertEqual(gate.sigma_d(0.21), 0.30)
        self.assertEqual(gate.sigma_d(0.21, s_aa=0.35), 0.35)

    def test_weighted_headroom_and_t_lower_bound(self):
        groups = [
            {"family_id": "A", "items": [item("a1", True), item("a2", False)]},
            {"family_id": "B", "items": [item("b1", True)]},
            {"family_id": "C", "items": [item("c1", False), item("c2", False)]},
        ]
        m = {"a1": 0.2, "a2": 0.6, "b1": 0.4, "c1": 1.0, "c2": None}
        v = {"a1": 1.0, "a2": 0.0, "b1": 0.0, "c1": 0.0, "c2": None}
        stats = gate.gate_statistics(groups, m, v, sigma=0.30)
        self.assertAlmostEqual(stats["h_MO"], (0.8 + 0.6) / 2)
        self.assertAlmostEqual(stats["h_nonMO"], (0.4 + 0.0) / 2)
        self.assertAlmostEqual(stats["h_C_w"], 35 / 43 * 0.7 + 8 / 43 * 0.2)
        self.assertEqual((stats["t_groups"], stats["mo_groups"]), (2, 2))
        self.assertAlmostEqual(stats["v_mean"], (0.5 + 0.0 + 0.0) / 3)
        values = [0.5, 0.6, 0.4, 0.55]
        expected = 0.5125 - gate.t_quantile(0.975, 3) * 0.08539125638299666 / 2
        self.assertAlmostEqual(gate.t_lower_bound(values), expected)
        self.assertIsNotNone(gate.bca_lower_bound(values * 3, seed=1, resamples=2000))

    def test_missing_rules(self):
        self.assertEqual(gate.item_mean([1.0, None, 0.5], minimum_valid=2), 0.75)
        self.assertIsNone(gate.item_mean([1.0, None, None], minimum_valid=2))
        self.assertEqual(gate.item_mean([None, 0.5], minimum_valid=1), 0.5)
        self.assertIsNone(gate.item_mean([None], minimum_valid=1))

    def test_s_pilot_leaves_out_groups_not_on_412_only(self):
        groups = [
            {"family_id": "A", "items": [item("a1", True)]},
            {"family_id": "B", "items": [item("b1", True)]},
            {"family_id": "M", "items": [item("m1", True), item("m2", True, "3.5.16")]},
        ]
        bprime = {"a1": 0.5, "b1": 0.9, "m1": 0.0, "m2": 0.0}
        base = {"a1": 0.5, "b1": 0.5, "m1": 1.0, "m2": 1.0}
        self.assertAlmostEqual(gate.s_pilot(groups, bprime, base), 0.28284271247461906)


class DecisionTests(unittest.TestCase):
    def stats(self, h_c_w, lower, v, t_groups=12, mo_groups=11):
        return {"h_C_w": h_c_w, "h_T_lower_t": lower, "v_mean": v, "threshold": 0.284, "t_groups": t_groups, "mo_groups": mo_groups}

    def test_eight_combinations(self):
        table = {
            (True, True, True): "GO",
            (True, True, False): "GO",
            (True, False, True): "HOLD (U-G24)",
            (True, False, False): "HOLD (U-G24)",
            (False, True, True): "USER",
            (False, True, False): "USER",
            (False, False, True): "USER",
            (False, False, False): "HOLD",
        }
        for (g1, g1t, g2), expected in table.items():
            with self.subTest(g1=g1, g1t=g1t, g2=g2):
                stats = self.stats(0.3 if g1 else 0.2, 0.3 if g1t else 0.1, 0.2 if g2 else 0.1)
                self.assertEqual(gate.decide(stats)["decision"], expected)

    def test_undecidable_cases_go_to_the_user(self):
        good = self.stats(0.4, 0.4, 0.2)
        cases = [
            gate.decide(good, aa={"drift": True}),
            gate.decide(good, invalid_shares={"Bp": 0.06}),
            gate.decide(good, strawman_failures=2),
            gate.decide(self.stats(0.4, 0.4, 0.2, t_groups=9)),
            gate.decide(self.stats(0.4, 0.4, 0.2, mo_groups=7)),
        ]
        for result in cases:
            self.assertEqual(result["decision"], "UNDECIDABLE")
        self.assertEqual(gate.decide(good, invalid_shares={"Bp": 0.05})["decision"], "GO")


class AaTests(unittest.TestCase):
    def test_drift_needs_a_large_difference_and_a_ci_without_zero(self):
        groups = [{"family_id": f"G{i}", "items": [item(f"q{i}", True)]} for i in range(6)]
        rep1 = {f"q{i}": 0.8 for i in range(6)}
        rep2 = {f"q{i}": 0.7 + 0.01 * i for i in range(6)}
        rep2["q5"] = None
        result = gate.aa_metrics(rep1, rep2, groups, pass_pairs=[(1.0, 1.0), (0.5, 1.0)])
        self.assertEqual(result["groups"], 5)
        self.assertTrue(result["drift"])
        self.assertEqual(result["judge_pass_disagreement"], 0.5)
        self.assertEqual(result["m_agreement"], 0.0)
        same = gate.aa_metrics(rep1, dict(rep1), groups)
        self.assertFalse(same["drift"])
        self.assertEqual(same["m_agreement"], 1.0)


class SimulationTests(unittest.TestCase):
    def test_same_seed_same_table(self):
        first = gate.go_probability(0.30, 0.30, 0.15, simulations=50, seed=7)
        second = gate.go_probability(0.30, 0.30, 0.15, simulations=50, seed=7)
        self.assertEqual(first, second)
        self.assertEqual(len(first), 36)
        self.assertEqual(first[(0.1, 0.1)], 0.0)
        self.assertGreater(first[(0.6, 0.6)], first[(0.3, 0.3)])


if __name__ == "__main__":
    unittest.main()
