#!/usr/bin/env python3
"""Average repeated timings for each setup in the experiment."""
import argparse
import csv
from collections import defaultdict
import math
from pathlib import Path
from statistics import mean


RESULTS_DIR = Path(__file__).resolve().parents[1] / "results"
# Include the input and codec settings so only repetitions of the same trial are averaged.
SETUP = (
    "file", "bandwidth_mbps", "latency_ms", "loss_percent", "threads", "algorithm",
    "configuration", "chunk_bytes", "file_bytes", "original_bytes", "network_label", "mode", "run_id",
)


def discover_csvs():
    paths = []
    for path in sorted(RESULTS_DIR.rglob("*.csv")):
        with path.open(newline="", encoding="utf-8-sig") as source:
            if "schema_version" in (csv.DictReader(source).fieldnames or ()):
                paths.append(path)
    if not paths:
        raise ValueError(f"No benchmark CSVs under {RESULTS_DIR}")
    return paths


def read_timings(paths, metric):
    groups = defaultdict(dict)
    required = {*SETUP, "schema_version", "verified", "iteration", "compressed_bytes", metric}
    for path in paths:
        with path.open(newline="", encoding="utf-8-sig") as source:
            reader = csv.DictReader(source)
            missing = required.difference(reader.fieldnames or ())
            if missing:
                raise ValueError(f"{path} is missing {', '.join(sorted(missing))}")
            for row in reader:
                if row["schema_version"] != "1" or (row["verified"] or "").lower() != "true":
                    raise ValueError(f"{path}:{reader.line_num}: expected a verified version 1 trial")
                repeats = groups[tuple(row[name] for name in SETUP)]
                iteration = row["iteration"]
                if iteration in repeats:
                    raise ValueError(f"{path}:{reader.line_num}: duplicate iteration {iteration}")
                timing = float(row[metric] or "nan")
                if not math.isfinite(timing) or timing <= 0:
                    raise ValueError(f"{path}:{reader.line_num}: invalid {metric}")
                repeats[iteration] = timing, int(row["compressed_bytes"])
    if not groups:
        raise ValueError("No measurements found")
    return groups


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("csv", nargs="*", type=Path, help="Trial CSVs (default: search results/)")
    parser.add_argument("--output-dir", type=Path, default=RESULTS_DIR / "analysis")
    parser.add_argument("--metric", choices=("phase_total_ns", "end_to_end_ns"), default="phase_total_ns")
    args = parser.parse_args()
    output = args.output_dir / "summary.csv"
    try:
        paths = args.csv or discover_csvs()
        if output.resolve() in {path.resolve() for path in paths}:
            raise ValueError("Choose a summary directory separate from the input CSV")
        groups = read_timings(paths, args.metric)
        output.parent.mkdir(parents=True, exist_ok=True)
        with output.open("w", newline="", encoding="utf-8") as dest:
            writer = csv.writer(dest)
            writer.writerow((*SETUP, "n", "metric", "mean_ns", "mean_compressed_bytes"))
            for setup, repeats in sorted(groups.items()):
                timings, sizes = zip(*repeats.values())
                writer.writerow((*setup, len(repeats), args.metric, mean(timings), mean(sizes)))
    except (OSError, ValueError) as error:
        parser.exit(2, f"{error}\n")
    print(f"Wrote {len(groups)} mean timings to {output}")


if __name__ == "__main__":
    main()
