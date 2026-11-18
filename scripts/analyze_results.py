#!/usr/bin/env python3
"""Summarize verified benchmark CSVs without third-party dependencies."""
import argparse
import csv
import math
from pathlib import Path
import statistics
import sys
from collections import defaultdict


CONDITION = (
    "run_id", "mode", "network_label", "bandwidth_mbps", "latency_ms",
    "loss_percent", "seed", "file", "file_bytes", "original_bytes", "sampled",
    "sha256", "threads", "chunk_bytes", "chunks",
)
GROUP = CONDITION + ("algorithm", "configuration")
METRICS = ("end_to_end_ns", "phase_total_ns")
# Student t .975 quantiles; use the next lower tabulated df above 30
# (conservative), tending to the normal limit only at df >= 100000.
T95 = (12.7062, 4.3027, 3.1824, 2.7764, 2.5706, 2.4469, 2.3646,
       2.3060, 2.2622, 2.2281, 2.2010, 2.1788, 2.1604, 2.1448,
       2.1314, 2.1199, 2.1098, 2.1009, 2.0930, 2.0860, 2.0796,
       2.0739, 2.0687, 2.0639, 2.0595, 2.0555, 2.0518, 2.0484,
       2.0452, 2.0423)


def critical_t(df):
    if df < 1:
        raise ValueError("A confidence interval needs at least two repetitions")
    if df <= 30:
        return T95[int(df) - 1]
    value = T95[-1]
    for threshold, candidate in ((40, 2.0211), (60, 2.0003), (120, 1.9799),
                                  (100000, 1.9600)):
        if df >= threshold:
            value = candidate
    return value


def describe(values):
    mean = statistics.mean(values)
    n = len(values)
    sd = statistics.stdev(values) if n > 1 else None
    margin = critical_t(n - 1) * sd / math.sqrt(n) if sd is not None else None
    return {"n": n, "mean_ns": mean, "median_ns": statistics.median(values),
            "stdev_ns": sd, "ci95_lower_ns": mean - margin if margin is not None else None,
            "ci95_upper_ns": mean + margin if margin is not None else None}


def read_groups(paths, metric):
    groups = defaultdict(list)
    seen = set()
    required = set(GROUP) | {metric, "iteration", "verified", "schema_version"}
    for path in paths:
        with Path(path).open(newline="", encoding="utf-8-sig") as source:
            reader = csv.DictReader(source)
            missing = required - set(reader.fieldnames or ())
            if missing:
                raise ValueError(f"{path}: missing columns: {', '.join(sorted(missing))}")
            for line, row in enumerate(reader, 2):
                if row["schema_version"] != "1":
                    raise ValueError(f"{path}:{line}: unsupported schema version")
                if row["verified"].lower() != "true":
                    raise ValueError(f"{path}:{line}: unverified measurement")
                key = tuple(row[name] for name in GROUP)
                identity = key + (row["iteration"],)
                if identity in seen:
                    raise ValueError(f"{path}:{line}: duplicate measurement (same run and iteration)")
                seen.add(identity)
                try:
                    value = float(row[metric])
                except (ValueError, TypeError):
                    raise ValueError(f"{path}:{line}: invalid {metric}") from None
                if not math.isfinite(value) or value <= 0:
                    raise ValueError(f"{path}:{line}: {metric} must be finite and positive")
                groups[key].append(value)
    if not groups:
        raise ValueError("No measurements found")
    return groups


def summarize(groups, metric):
    summaries = []
    comparisons = []
    baselines = {}
    for key, values in sorted(groups.items()):
        row = dict(zip(GROUP, key))
        row.update(metric=metric, **describe(values))
        summaries.append(row)
        if row["algorithm"] == "none":
            condition = key[:len(CONDITION)]
            if condition in baselines:
                raise ValueError("Multiple baseline configurations for the same condition")
            baselines[condition] = values
    for key, values in sorted(groups.items()):
        fields = dict(zip(GROUP, key))
        if fields["algorithm"] == "none":
            continue
        baseline = baselines.get(key[:len(CONDITION)])
        result = dict(fields, metric=metric, n=len(values), baseline_n=len(baseline or []),
                      mean_ns=statistics.mean(values), baseline_mean_ns=None, speedup=None,
                      saved_ns=None, saved_ci95_lower_ns=None, saved_ci95_upper_ns=None,
                      outcome="missing_baseline")
        if baseline:
            raw_mean = statistics.mean(baseline)
            result.update(baseline_mean_ns=raw_mean,
                          speedup=raw_mean / result["mean_ns"],
                          saved_ns=raw_mean - result["mean_ns"],
                          outcome="insufficient_repetitions")
            if min(len(baseline), len(values)) >= 2:
                # Independent-sample difference, conservative df (no assumed pairing).
                se = math.sqrt(statistics.variance(baseline) / len(baseline)
                               + statistics.variance(values) / len(values))
                margin = critical_t(min(len(baseline), len(values)) - 1) * se
                low, high = result["saved_ns"] - margin, result["saved_ns"] + margin
                result.update(saved_ci95_lower_ns=low, saved_ci95_upper_ns=high,
                              outcome=("supported_faster" if low > 0 else
                                       "supported_slower" if high < 0 else "inconclusive"))
        comparisons.append(result)
    return summaries, comparisons


def write_csv(path, rows, fields):
    with path.open("w", newline="", encoding="utf-8") as target:
        writer = csv.DictWriter(target, fieldnames=fields)
        writer.writeheader()
        writer.writerows(rows)


def compare_threads(groups, metric):
    """Hold codec and chunking fixed when comparing one worker to many."""
    thread_index = GROUP.index("threads")
    single = {}
    for key, values in groups.items():
        if key[thread_index] == "1":
            single[key[:thread_index] + key[thread_index + 1:]] = values
    comparisons = []
    for key, values in sorted(groups.items()):
        if key[thread_index] == "1":
            continue
        baseline = single.get(key[:thread_index] + key[thread_index + 1:])
        row = dict(zip(GROUP, key))
        row.update(metric=metric, n=len(values), single_thread_n=len(baseline or []),
                   mean_ns=statistics.mean(values), single_thread_mean_ns=None,
                   speedup_vs_one_thread=None, saved_ns=None,
                   saved_ci95_lower_ns=None, saved_ci95_upper_ns=None,
                   outcome="missing_single_thread_baseline")
        if baseline:
            one_mean = statistics.mean(baseline)
            row.update(single_thread_mean_ns=one_mean,
                       speedup_vs_one_thread=one_mean / row["mean_ns"],
                       saved_ns=one_mean - row["mean_ns"], outcome="insufficient_repetitions")
            if min(len(values), len(baseline)) > 1:
                se = math.sqrt(statistics.variance(baseline) / len(baseline)
                               + statistics.variance(values) / len(values))
                margin = critical_t(min(len(values), len(baseline)) - 1) * se
                low, high = row["saved_ns"] - margin, row["saved_ns"] + margin
                row.update(saved_ci95_lower_ns=low, saved_ci95_upper_ns=high,
                           outcome=("supported_faster" if low > 0 else
                                    "supported_slower" if high < 0 else "inconclusive"))
        comparisons.append(row)
    return comparisons


def observations(comparisons, metric):
    lines = ["# Observed compression comparisons", "",
             f"Timing metric: `{metric}`. Speedup = baseline mean / codec mean; values above 1 favor compression.",
             "", "Every comparison uses the uncompressed baseline from the same run, file hash, thread count, chunk size, and network condition.",
             "Intervals are descriptive 95% Student-t intervals of means. Difference intervals use independent-sample standard errors and conservative degrees of freedom. They assume independent repetitions and do not correct for multiple comparisons.",
             "A supported win means the interval for time saved is above zero. One repetition cannot support such a claim. These are exploratory observations, not universal packet-loss thresholds.", ""]
    scan_fields = tuple(x for x in GROUP if x not in ("run_id", "loss_percent"))
    scans = defaultdict(list)
    for row in comparisons:
        scans[tuple(row[x] for x in scan_fields)].append(row)
    for key, rows in sorted(scans.items()):
        fields = dict(zip(scan_fields, key))
        lines += [f"## {fields['file']} / {fields['algorithm']} / {fields['threads']} thread(s)", "",
                  f"Configuration: `{fields['configuration']}`; chunk bytes: {fields['chunk_bytes']}; "
                  f"bandwidth target: {fields['bandwidth_mbps']} Mbps; one-way delay target: {fields['latency_ms']} ms; "
                  f"network: {fields['network_label']}; mode: {fields['mode']}; sampled: {fields['sampled']}.", "",
                  "| Loss target (%) | Speedup | Repetitions (codec / baseline) | Outcome | Run |",
                  "| --- | --- | --- | --- | --- |"]
        def loss_sort(row):
            try:
                return float(row["loss_percent"])
            except ValueError:
                return math.inf
        ordered = sorted(rows, key=loss_sort)
        for row in ordered:
            speed = f"{row['speedup']:.4f}" if row["speedup"] is not None else "unavailable"
            lines.append(f"| {row['loss_percent']} | {speed} | {row['n']} / {row['baseline_n']} | {row['outcome']} | {row['run_id']} |")
        wins = [r for r in ordered if r["outcome"] == "supported_faster"]
        lines.append("")
        if wins:
            first = wins[0]
            lines.append(f"Lowest sampled loss target with a supported win: {first['loss_percent']}%. "
                         "This is a sampled operating point, not an interpolated or monotonic break-even threshold.")
            if any(loss_sort(r) > loss_sort(first) and r["outcome"] != "supported_faster" for r in ordered):
                lines.append("Higher sampled losses include a non-winning or inconclusive result; a single threshold is not supported.")
        else:
            lines.append("No sampled loss target has a supported compression win.")
        lines.append("")
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", nargs="+", type=Path, help="One or more raw result CSV files")
    parser.add_argument("--output-dir", type=Path, default=Path("results/analysis"))
    parser.add_argument("--metric", choices=METRICS, default="end_to_end_ns")
    args = parser.parse_args(argv)
    try:
        inputs = {path.resolve() for path in args.csv}
        for filename in ("summary.csv", "comparisons.csv", "thread_comparisons.csv", "observations.md"):
            if (args.output_dir / filename).resolve() in inputs:
                raise ValueError("Analysis output would overwrite an input; choose a different --output-dir")
        groups = read_groups(args.csv, args.metric)
        summaries, comparisons = summarize(groups, args.metric)
        thread_comparisons = compare_threads(groups, args.metric)
        args.output_dir.mkdir(parents=True, exist_ok=True)
        write_csv(args.output_dir / "summary.csv", summaries, list(summaries[0]))
        comparison_fields = list(comparisons[0]) if comparisons else list(GROUP) + ["metric", "outcome"]
        write_csv(args.output_dir / "comparisons.csv", comparisons, comparison_fields)
        thread_fields = list(thread_comparisons[0]) if thread_comparisons else list(GROUP) + ["metric", "outcome"]
        write_csv(args.output_dir / "thread_comparisons.csv", thread_comparisons, thread_fields)
        (args.output_dir / "observations.md").write_text(observations(comparisons, args.metric), encoding="utf-8")
    except (ValueError, OSError) as error:
        parser.exit(2, f"error: {error}\n")
    print(f"Analyzed {sum(map(len, groups.values()))} measurements into {args.output_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
