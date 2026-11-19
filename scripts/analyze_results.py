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
METRICS = ("phase_total_ns", "end_to_end_ns")
PAPER_METRICS = ("compression_ns", "transfer_ns", "decompression_ns",
                 "compression_ratio", "payload_throughput_bps")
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


def read_trials(paths, metric):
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
                trial = {}
                for field in (metric, *PAPER_METRICS):
                    if field not in row:
                        continue  # Older timing-only extracts can still be compared.
                    if field == "compression_ratio" and row[field] == "" and row["original_bytes"] == "0":
                        continue
                    try:
                        number = float(row[field])
                    except (ValueError, TypeError):
                        raise ValueError(f"{path}:{line}: invalid {field}") from None
                    if not math.isfinite(number) or number < 0:
                        raise ValueError(f"{path}:{line}: {field} must be finite and non-negative")
                    if field == metric and number == 0:
                        raise ValueError(f"{path}:{line}: {metric} must be positive for a speedup comparison")
                    trial[field] = number
                groups[key].append(trial)
    if not groups:
        raise ValueError("No measurements found")
    return groups


def compare_times(reference, values):
    """Positive savings mean the codec or extra workers finished sooner."""
    mean = statistics.mean(values)
    reference_mean = statistics.mean(reference)
    saved = reference_mean - mean
    result = dict(speedup=reference_mean / mean, saved_ns=saved,
                  saved_ci95_lower_ns=None, saved_ci95_upper_ns=None,
                  outcome="insufficient_repetitions")
    n = min(len(reference), len(values))
    if n >= 2:
        # Shuffled trials have no natural pairing. Use the smaller degrees of freedom.
        se = math.sqrt(statistics.variance(reference) / len(reference)
                       + statistics.variance(values) / len(values))
        margin = critical_t(n - 1) * se
        low, high = saved - margin, saved + margin
        result.update(saved_ci95_lower_ns=low, saved_ci95_upper_ns=high,
                      outcome=("supported_faster" if low > 0 else
                               "supported_slower" if high < 0 else "inconclusive"))
    return result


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
            result.update(baseline_mean_ns=statistics.mean(baseline), **compare_times(baseline, values))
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
        row = dict(zip(GROUP, key))
        if row["threads"] == "1" or row["algorithm"] == "none":
            continue
        baseline = single.get(key[:thread_index] + key[thread_index + 1:])
        row.update(metric=metric, n=len(values), single_thread_n=len(baseline or []),
                   mean_ns=statistics.mean(values), single_thread_mean_ns=None,
                   speedup_vs_one_thread=None, saved_ns=None,
                   saved_ci95_lower_ns=None, saved_ci95_upper_ns=None,
                   outcome="missing_single_thread_baseline")
        if baseline:
            comparison = compare_times(baseline, values)
            row["single_thread_mean_ns"] = statistics.mean(baseline)
            row["speedup_vs_one_thread"] = comparison.pop("speedup")
            row.update(comparison)
        comparisons.append(row)
    return comparisons


def observations(comparisons, metric):
    lines = ["# Observed compression comparisons", "",
             f"Speedup uses `{metric}`. Dividing mean raw time by mean codec time gives values above 1 when compression is faster.",
             "", "Every comparison uses the uncompressed baseline from the same run, file hash, thread count, chunk size, and network condition.",
             "Intervals are descriptive 95% Student-t intervals of means. Difference intervals use independent-sample standard errors and conservative degrees of freedom. They assume independent repetitions and do not correct for multiple comparisons.",
             "A supported win means the interval for time saved is above zero. Estimating that interval requires repeated trials.", ""]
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
        if fields["mode"] != "run" or fields["network_label"] == "external-uncontrolled":
            lines.append("Use a controlled network run to compare packet-loss targets.")
        elif len({loss_sort(r) for r in ordered}) < 2:
            lines.append("Only one loss target was tested for this comparison.")
        elif wins:
            first = wins[0]
            lines.append(f"The lowest sampled loss target with a supported win was {first['loss_percent']}%. "
                         "Locating a crossing between sampled levels requires further measurements.")
            if any(loss_sort(r) > loss_sort(first) and r["outcome"] != "supported_faster" for r in ordered):
                lines.append("Higher loss targets gave mixed outcomes.")
        else:
            lines.append("No sampled loss target has a supported compression win.")
        lines.append("")
    return "\n".join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", nargs="+", type=Path, help="One or more raw result CSV files")
    parser.add_argument("--output-dir", type=Path, default=Path("results/analysis"))
    parser.add_argument("--metric", choices=METRICS, default="phase_total_ns",
                        help="Time used for speedups (default: sum of the three phases)")
    args = parser.parse_args(argv)
    try:
        inputs = {path.resolve() for path in args.csv}
        for filename in ("summary.csv", "comparisons.csv", "thread_comparisons.csv", "observations.md"):
            if (args.output_dir / filename).resolve() in inputs:
                raise ValueError("Analysis output would overwrite an input; choose a different --output-dir")
        trials = read_trials(args.csv, args.metric)
        groups = {key: [t[args.metric] for t in repeats] for key, repeats in trials.items()}
        summaries, comparisons = summarize(groups, args.metric)
        for row in summaries:
            repeats = trials[tuple(row[field] for field in GROUP)]
            for field in PAPER_METRICS:
                # Average the per-transfer measurements, giving each repeat equal weight.
                row["mean_" + field] = (statistics.mean(t[field] for t in repeats)
                                        if all(field in t for t in repeats) else None)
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
