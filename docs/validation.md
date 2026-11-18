# Implementation validation (2026-11-09)

These checks establish that the implementation works. They are not a completed study or evidence of a general compression threshold. The report PDF was not modified.

## Automated checks

- Windows 11, Oracle JDK 25, Maven 3.9.15: `mvn verify` passed **52 tests**, no failures, errors, or skipped tests.
- Ubuntu under WSL2, kernel 6.6.87.2-microsoft-standard-WSL2, OpenJDK 21.0.12.1, Maven 3.8.7: the same **52 tests** passed, including Linux native codec loading.
- `python -m unittest discover -s scripts/tests -v`: **7 tests** passed for analysis grouping, baselines, uncertainty, invalid/duplicate measurements, worker comparisons, and namespace planning.
- The packaged Linux receiver was started and terminated with SIGTERM; it exited without an erroneous failure message. The matrix runner's temporary namespaces were absent after cleanup.

## Actual controlled-network check

Ran `scripts/run_network_matrix.py` in WSL as root, using a separately built Linux jar, with:

- All six modes (`none`, Deflate, LZ4, Zstandard, Brotli, LZMA2).
- 1 and 2 workers; fixed 64 KiB chunks.
- First 256 KiB of `dickens`, explicitly marked `sampled=true`.
- 100 Mbps rate target, 10 ms one-way delay, 0% and 1% independent loss targets in both directions.
- One warmup round and three measured repetitions per configuration and condition.

All **72 measured transfers** passed receiver SHA-256 verification. The 0% condition's two router qdiscs recorded zero drops. The 1% condition recorded 39 forward and 54 reverse drops across the warmups and measured transfers. These are observed counters, not an assertion that achieved loss equals the configured percentage. Qdiscs were recreated between conditions so counters are not cumulative across conditions.

Raw rows, metadata, qdisc counters, and matrix commands are in `results/netem-validation/`. Analysis successfully produced `summary.csv`, `comparisons.csv`, `thread_comparisons.csv`, and `observations.md` in `results/netem-validation-analysis/`.

This check shared the physical host with other validation/build activity, used a prefix of one corpus file, and had only three repetitions. Its timings and exploratory intervals must not be used as final paper results. Repeat the documented campaign under controlled machine load before interpreting RQ1 or RQ2.

## Full-corpus integrity check

The packaged Windows executable processed all **12 complete Silesia files**, totaling **211938580 original bytes**, using all six modes and worker counts 1 and 2. All **144 measured transfers** verified successfully. Fixed 1 MiB chunks were used throughout; every row has `sampled=false`. The raw baseline recorded zero compression and decompression time, and each phase sum was checked against its component durations.

The check used zero warmups and one repetition per configuration, on loopback, while other validation work ran on the host. It establishes full-data correctness rather than reliable performance rankings. The analyzer correctly leaves uncertainty estimates unavailable for these single-repetition groups.

The completed CSV and metadata are `results/corpus-verified.csv` and `results/corpus-verified.csv.metadata.properties`; generated analysis is in `results/corpus-verified-analysis/`. Reproduce with a fresh output filename:

```sh
java --enable-native-access=ALL-UNNAMED -Xmx2g -jar target/experiment.jar local --output results/corpus-verified-new.csv --threads 1,2 --warmups 0 --repetitions 1
python3 scripts/analyze_results.py results/corpus-verified-new.csv --output-dir results/corpus-verified-new-analysis
```

## Reproduction

Build on the operating system where the jar will execute, because Brotli4j selects its native artifact during the Maven build. The validation used a separate build directory to retain both the Windows and Linux executables. Generated CSVs and build artifacts remain local and are excluded from Git.

The temporary duplicate build directory was removed during repository cleanup. Rebuild on Linux to repeat the network validation; the existing measurement files remain in `results/`.

```sh
mvn verify
python3 -m unittest discover -s scripts/tests -v
sudo python3 scripts/run_network_matrix.py --bandwidths 100 --latencies 10 --losses 0,1 --files dickens --threads 1,2 --max-bytes 262144 --chunk-bytes 65536 --warmups 1 --repetitions 3 --timeout-ms 60000 --output-dir results/netem-validation-new
python3 scripts/analyze_results.py results/netem-validation-new/*.csv --output-dir results/netem-validation-new-analysis
```

## Repository cleanup verification (2026-11-09)

- Moved the corpus to `data/silesia/`, the unchanged draft to `docs/Student_Conference.pdf`, and partial runs from `tmp/` to `results/archive/interrupted-validation/`. SHA-256 checks confirmed all 37 existing corpus, measurement/analysis, and draft files were preserved byte-for-byte. Archived partial-run metadata remains as originally recorded and must not be interpreted as proof of completion.
- Removed the compatibility `Node` entry point and the two unused decompression overloads from `ChunkProcessor`; the application still uses per-chunk bounds, ordered processing, and the same worker execution logic. CSV schema and provenance logging are unchanged.
- `mvn clean verify`: 52 Java tests passed. `python -B -m unittest discover -s scripts/tests -v`: 7 Python tests passed.
- Packaged Windows smoke run with three repetitions: 36 verified rows across all six modes and workers 1/2. The analyzer generated 12 summary groups plus baseline/thread comparisons and observations in `results/cleanup-check/analysis/`. Raw CSV and metadata are in `results/cleanup-check/`. These sampled loopback checks validate the logging/analysis workflow; they are not research measurements.
- The network runner's dry run uses the new corpus path. A live Linux network campaign was not repeated for this cleanup.
- Build output was cleaned after verification with `mvn clean`. Temporary duplicate builds, PDF renderings, Python caches, and the empty `.mvn/` directory were moved to the Recycle Bin.
