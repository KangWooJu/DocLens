"""Phase 6 start gate (design v0.10 §3.4 and §3.5): tuning split, gate statistics, decision table, A/A checks and
the GO probability simulation. Stdlib only; works on plain values, so it never reads run files itself.

Groups are question families: {"family_id", "items": [{"question_id", "metadata_only", "project_version",
"version_pair": {"from", "to"}}]}.
"""

import hashlib
import json
import math
import random
import statistics
import sys

SPLIT_ALGORITHM = (
    "phase6-split-v1: 3.4.13 groups to dev; 6 strata; family_id order; "
    "one Random(seed) shuffles each stratum in order; even positions confirm"
)
SPLIT_SEED = 20261214

# (a) has a non-metadata-only item, (c) has a metadata-only item, (b) every item runs on 4.1.2; (a no, c no) is empty
STRATA = [
    (True, True, True),
    (True, True, False),
    (True, False, True),
    (True, False, False),
    (False, True, True),
    (False, True, False),
]

MIN_CONFIRM_T_GROUPS = 10
MIN_CONFIRM_MO_GROUPS = 8

# eval composition (question set README, public counts): 35 of 43 items metadata-only
WEIGHT_MO, WEIGHT_NON_MO = 35 / 43, 8 / 43
SIGMA_FLOOR = 0.30
EVAL_GROUPS = 37
MDE_FACTOR = 2.88
G2_THRESHOLD = 0.15
AA_DRIFT = 0.05


def has_t_items(group):
    return any(not item["metadata_only"] for item in group["items"])


def has_mo_items(group):
    return any(item["metadata_only"] for item in group["items"])


def all_on_412(group):
    return all(item["project_version"] == "4.1.2" for item in group["items"])


def fixed_dev(group):
    return any(item["version_pair"]["from"] == "3.4.13" for item in group["items"])


def stratum(group):
    return (has_t_items(group), has_mo_items(group), all_on_412(group))


def draw(groups, seed):
    """(confirm ids, dev ids) for one seed"""
    rng = random.Random(seed)
    ordered = []
    for key in STRATA:
        members = sorted(group["family_id"] for group in groups if not fixed_dev(group) and stratum(group) == key)
        rng.shuffle(members)
        ordered += members
    confirm = ordered[0::2]
    dev = ordered[1::2] + sorted(group["family_id"] for group in groups if fixed_dev(group))
    return sorted(confirm), sorted(dev)


def minimums(confirm, groups):
    """(G1-T groups, MO groups) of the confirm half under the current labels"""
    chosen = [group for group in groups if group["family_id"] in set(confirm)]
    return sum(map(has_t_items, chosen)), sum(map(has_mo_items, chosen))


def list_sha256(ids):
    return hashlib.sha256(("\n".join(sorted(ids)) + "\n").encode()).hexdigest()


def split(groups, seed=SPLIT_SEED, tries=100):
    """Split record: the first seed from seed on whose confirm half meets both minimums"""
    unknown = [group["family_id"] for group in groups if stratum(group) not in STRATA and not fixed_dev(group)]
    if unknown:
        raise ValueError(f"groups without a stratum: {unknown}")
    for attempt in range(tries):
        confirm, dev = draw(groups, seed + attempt)
        t_groups, mo_groups = minimums(confirm, groups)
        if t_groups >= MIN_CONFIRM_T_GROUPS and mo_groups >= MIN_CONFIRM_MO_GROUPS:
            return {
                "seed": seed + attempt,
                "requested_seed": seed,
                "tries": attempt + 1,
                "algorithm": SPLIT_ALGORITHM,
                "python": sys.version.split()[0],
                "confirm": confirm,
                "dev": dev,
                "confirm_sha256": list_sha256(confirm),
                "dev_sha256": list_sha256(dev),
                "confirm_t_groups": t_groups,
                "confirm_mo_groups": mo_groups,
            }
    raise ValueError(f"no seed in {seed}..{seed + tries - 1} meets the confirm minimums")


def split_text(record):
    """split-seed.txt content"""
    return json.dumps(record, indent=2, ensure_ascii=False) + "\n"


# Student t quantile from the regularized incomplete beta function (Numerical Recipes continued fraction)


def _beta_fraction(a, b, x):
    tiny = 1e-300
    c, d = 1.0, 1.0 - (a + b) * x / (a + 1.0)
    d = 1.0 / (d if abs(d) > tiny else tiny)
    result = d
    for m in range(1, 300):
        for numerator in (
            m * (b - m) * x / ((a + 2 * m - 1) * (a + 2 * m)),
            -(a + m) * (a + b + m) * x / ((a + 2 * m) * (a + 2 * m + 1)),
        ):
            d = 1.0 + numerator * d
            d = 1.0 / (d if abs(d) > tiny else tiny)
            c = 1.0 + numerator / c
            c = c if abs(c) > tiny else tiny
            result *= d * c
        if abs(d * c - 1.0) < 1e-15:
            break
    return result


def _incomplete_beta(a, b, x):
    if x <= 0:
        return 0.0
    if x >= 1:
        return 1.0
    front = math.exp(math.lgamma(a + b) - math.lgamma(a) - math.lgamma(b) + a * math.log(x) + b * math.log(1 - x))
    if x < (a + 1) / (a + b + 2):
        return front * _beta_fraction(a, b, x) / a
    return 1.0 - front * _beta_fraction(b, a, 1 - x) / b


def t_cdf(value, df):
    tail = 0.5 * _incomplete_beta(df / 2, 0.5, df / (df + value * value))
    return 1 - tail if value > 0 else tail


def t_quantile(p, df):
    low, high = -1000.0, 1000.0
    for _ in range(200):
        middle = (low + high) / 2
        if t_cdf(middle, df) < p:
            low = middle
        else:
            high = middle
    return (low + high) / 2


def t_lower_bound(values):
    """One-sided use of the two-sided 95% t interval: mean - t(0.975, n-1) * s / sqrt(n)"""
    n = len(values)
    if n < 2:
        return None
    return statistics.mean(values) - t_quantile(0.975, n - 1) * statistics.stdev(values) / math.sqrt(n)


def bca_lower_bound(values, seed, resamples=10000, alpha=0.025):
    """BCa bootstrap lower bound of the mean (reported only, never decides)"""
    n = len(values)
    if n < 3 or len(set(values)) == 1:
        return None
    rng = random.Random(seed)
    mean = statistics.mean(values)
    means = sorted(statistics.fmean(rng.choices(values, k=n)) for _ in range(resamples))
    below = sum(1 for value in means if value < mean) / resamples
    normal = statistics.NormalDist()
    z0 = normal.inv_cdf(min(max(below, 1 / resamples), 1 - 1 / resamples))
    jack = [statistics.fmean(values[:i] + values[i + 1 :]) for i in range(n)]
    jack_mean = statistics.fmean(jack)
    numerator = sum((jack_mean - value) ** 3 for value in jack)
    denominator = 6 * sum((jack_mean - value) ** 2 for value in jack) ** 1.5
    acceleration = numerator / denominator if denominator else 0.0
    z = normal.inv_cdf(alpha)
    adjusted = normal.cdf(z0 + (z0 + z) / (1 - acceleration * (z0 + z)))
    return means[min(resamples - 1, max(0, int(adjusted * resamples)))]


# Item and group values


def item_mean(rep_scores, minimum_valid):
    """Mean over valid repetitions (None marks an invalid one), None when fewer than minimum_valid are valid"""
    valid = [score for score in rep_scores if score is not None]
    return statistics.fmean(valid) if len(valid) >= minimum_valid and valid else None


def group_means(groups, item_values, keep=lambda item: True):
    """family_id -> mean over its kept items with a value; groups without one are left out"""
    result = {}
    for group in groups:
        values = [item_values.get(item["question_id"]) for item in group["items"] if keep(item)]
        values = [value for value in values if value is not None]
        if values:
            result[group["family_id"]] = statistics.fmean(values)
    return result


def sigma_d(s_pilot, s_aa=None):
    return max(value for value in (s_pilot, SIGMA_FLOOR, s_aa) if value is not None)


def mde(sigma):
    return MDE_FACTOR * sigma / math.sqrt(EVAL_GROUPS)


def gate_statistics(groups, m_bprime, v_bprime, sigma, bca_seed=None):
    """G1, G1-T and G2 inputs from the confirm groups' item means of frozen B' (m and v, 0..1)"""
    headroom = {question_id: 1 - value for question_id, value in m_bprime.items() if value is not None}
    h_mo_groups = group_means(groups, headroom, lambda item: item["metadata_only"])
    h_t_groups = group_means(groups, headroom, lambda item: not item["metadata_only"])
    h_mo = statistics.fmean(h_mo_groups.values()) if h_mo_groups else None
    h_non_mo = statistics.fmean(h_t_groups.values()) if h_t_groups else None
    h_all = group_means(groups, headroom)
    v_groups = group_means(groups, {k: v for k, v in v_bprime.items() if v is not None})
    threshold = 2 * mde(sigma)
    return {
        "h_MO": h_mo,
        "h_nonMO": h_non_mo,
        "h_T": h_non_mo,
        "h_C_w": WEIGHT_MO * h_mo + WEIGHT_NON_MO * h_non_mo if h_mo is not None and h_non_mo is not None else None,
        "h_C": statistics.fmean(h_all.values()) if h_all else None,
        "h_T_lower_t": t_lower_bound(list(h_t_groups.values())),
        "h_T_lower_bca": bca_lower_bound(list(h_t_groups.values()), bca_seed) if bca_seed is not None else None,
        "t_groups": len(h_t_groups),
        "mo_groups": len(h_mo_groups),
        "v_mean": statistics.fmean(v_groups.values()) if v_groups else None,
        "sigma_d": sigma,
        "mde": mde(sigma),
        "threshold": threshold,
    }


DECISIONS = {
    (True, True, True): "GO",
    (True, True, False): "GO",
    (True, False, True): "HOLD (U-G24)",
    (True, False, False): "HOLD (U-G24)",
    (False, True, True): "USER",
    (False, True, False): "USER",
    (False, False, True): "USER",
    (False, False, False): "HOLD",
}


def decide(stats, aa=None, invalid_shares=None, strawman_failures=0):
    """Decision, the three criteria and the reasons the gate cannot decide (then the user decides)"""
    undecidable = []
    if aa and aa.get("drift"):
        undecidable.append("A/A drift")
    if any(share is not None and share > 0.05 for share in (invalid_shares or {}).values()):
        undecidable.append("invalid runs above 5% after the rerun")
    if strawman_failures >= 2:
        undecidable.append("strawman check failed twice")
    if stats["t_groups"] < MIN_CONFIRM_T_GROUPS or stats["mo_groups"] < MIN_CONFIRM_MO_GROUPS:
        undecidable.append("fewer than 10 valid G1-T groups or 8 MO groups")
    g1 = stats["h_C_w"] is not None and stats["h_C_w"] >= stats["threshold"]
    g1t = stats["h_T_lower_t"] is not None and stats["h_T_lower_t"] >= stats["threshold"]
    g2 = stats["v_mean"] is not None and stats["v_mean"] >= G2_THRESHOLD
    return {
        "G1": g1,
        "G1-T": g1t,
        "G2": g2,
        "decision": "UNDECIDABLE" if undecidable else DECISIONS[(g1, g1t, g2)],
        "undecidable": undecidable,
    }


def aa_metrics(rep1, rep2, groups, pass_pairs=()):
    """A/A of repetitions 1 and 2 (item m, None when invalid): group mean difference with its t 95% CI, s_AA,
    m_q agreement and the judge pass disagreement rate; only items valid in both repetitions count"""
    both = {q for q in rep1 if rep1[q] is not None and rep2.get(q) is not None}
    first = group_means(groups, {q: rep1[q] for q in both})
    second = group_means(groups, {q: rep2[q] for q in both})
    diffs = [first[family] - second[family] for family in first]
    mean = statistics.fmean(diffs) if diffs else None
    half = t_quantile(0.975, len(diffs) - 1) * statistics.stdev(diffs) / math.sqrt(len(diffs)) if len(diffs) > 1 else None
    ci = (mean - half, mean + half) if half is not None else None
    disagreements = [a != b for a, b in pass_pairs]
    return {
        "groups": len(diffs),
        "mean_difference": mean,
        "ci95": ci,
        "s_AA": statistics.stdev(diffs) if len(diffs) > 1 else None,
        "m_agreement": sum(1 for q in both if rep1[q] == rep2[q]) / len(both) if both else None,
        "judge_pass_disagreement": sum(disagreements) / len(disagreements) if disagreements else None,
        "drift": ci is not None and abs(mean) >= AA_DRIFT and not ci[0] <= 0 <= ci[1],
    }


def s_pilot(dev_groups, m_bprime, m_b):
    """SD over dev groups that run on 4.1.2 only (mixed groups out) of group m(B') - m(B)"""
    pure = [group for group in dev_groups if all_on_412(group)]
    bprime = group_means(pure, m_bprime)
    base = group_means(pure, m_b)
    diffs = [bprime[family] - base[family] for family in bprime if family in base]
    return statistics.stdev(diffs) if len(diffs) > 1 else None


def go_probability(sigma, group_sd, run_sd, n_mo=11, n_non_mo=12, simulations=10000, seed=0, reps=3):
    """{(h_MO, h_nonMO): share of simulated gates with G1 and G1-T} over the 0.10..0.60 grid"""
    rng = random.Random(seed)
    grid = [round(0.1 * step, 2) for step in range(1, 7)]
    threshold = 2 * mde(sigma)
    t_value = t_quantile(0.975, n_non_mo - 1)
    noise = run_sd / math.sqrt(reps)
    table = {}
    for h_mo in grid:
        for h_non_mo in grid:
            go = 0
            for _ in range(simulations):
                mo = [rng.gauss(h_mo, group_sd) + rng.gauss(0, noise) for _ in range(n_mo)]
                non_mo = [rng.gauss(h_non_mo, group_sd) + rng.gauss(0, noise) for _ in range(n_non_mo)]
                weighted = WEIGHT_MO * statistics.fmean(mo) + WEIGHT_NON_MO * statistics.fmean(non_mo)
                lower = statistics.fmean(non_mo) - t_value * statistics.stdev(non_mo) / math.sqrt(n_non_mo)
                go += weighted >= threshold and lower >= threshold
            table[(h_mo, h_non_mo)] = go / simulations
    return table


def load_groups(rubrics_path):
    """Question families of a rubrics JSONL with the fields the split and the statistics need"""
    families = {}
    for line in open(rubrics_path, encoding="utf-8"):
        if line.strip():
            rubric = json.loads(line)
            entry = {key: rubric[key] for key in ("question_id", "metadata_only", "project_version", "version_pair")}
            families.setdefault(rubric["family_id"], []).append(entry)
    return [{"family_id": family, "items": items} for family, items in sorted(families.items())]


def main(argv=None):
    import argparse

    parser = argparse.ArgumentParser(description="Phase 6 gate: tuning split and GO probability table")
    commands = parser.add_subparsers(dest="command", required=True)
    split_parser = commands.add_parser("split", help="write split-seed.txt from the tuning rubrics")
    split_parser.add_argument("rubrics")
    split_parser.add_argument("--seed", type=int, default=SPLIT_SEED)
    split_parser.add_argument("--out", required=True)
    simulate = commands.add_parser("simulate", help="print the GO probability table as JSON")
    simulate.add_argument("--sigma-d", type=float, required=True)
    simulate.add_argument("--group-sd", type=float, required=True)
    simulate.add_argument("--run-sd", type=float, required=True)
    simulate.add_argument("--simulations", type=int, default=10000)
    simulate.add_argument("--seed", type=int, required=True)
    args = parser.parse_args(argv)
    if args.command == "split":
        record = split(load_groups(args.rubrics), args.seed)
        out = open(args.out, "x", encoding="utf-8")
        with out:
            out.write(split_text(record))
        print(f"{args.out}: seed {record['seed']}, {len(record['confirm'])} confirm, {len(record['dev'])} dev groups")
        return
    table = go_probability(args.sigma_d, args.group_sd, args.run_sd, simulations=args.simulations, seed=args.seed)
    print(json.dumps({f"{h_mo:.1f},{h_non_mo:.1f}": share for (h_mo, h_non_mo), share in table.items()}, indent=1))


if __name__ == "__main__":
    main()
