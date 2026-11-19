# Compression network experiment

When does compression save enough TCP transfer time to pay for encoding and decoding? Does using more workers change the result? The experiment sends the same Silesia files raw and with Deflate, LZ4, Zstandard, Brotli, and LZMA2. Zstandard replaces standalone ANS in the conference draft.

## Build and check the pipeline

From the repository root, use JDK 21+, Maven 3.8+, and Python 3.10+. Build the JAR on the operating system where it will run so the bundled Brotli library matches. Windows may require the Microsoft Visual C++ runtime.

```sh
mvn clean verify
java -jar target/experiment.jar smoke --output results/smoke.csv
python scripts/analyze_results.py results/smoke.csv --output-dir results/smoke-analysis
```

The smoke run sends the first 64 KiB of one file over loopback, using all six modes with one and two workers. Expect 12 verified measurements. Its single repetition checks the pipeline. Estimating uncertainty requires repeated measurements. Choose a fresh output filename for each run.

## Run the controlled study

On Linux with iproute2 and ethtool installed, build the JAR as above. The matrix runner creates network namespaces and applies bandwidth, delay, and loss in both directions. Start with the smaller pilot in the [experimental protocol](docs/methodology.md) or run the default grid over all 12 complete files:

```sh
sudo python3 scripts/run_network_matrix.py --output-dir results/netem-study
python3 scripts/analyze_results.py results/netem-study/*.csv --output-dir results/netem-study-analysis
```

Each condition uses fixed 1 MiB chunks, worker counts of 1, 2, and 4, one warmup and five measured repetitions. Keep the CSVs with the run metadata and network counters. Back up measurements you want to keep because Git ignores `results/`.

The analyzer produces `summary.csv` with phase timings, ratio, and throughput, `comparisons.csv` with matched raw TCP baselines, and `thread_comparisons.csv` with one-worker baselines. The default timing measure adds compression, transfer, and decompression. `observations.md` summarizes the outcomes at the sampled loss levels.

Use `local` to run the full benchmark on loopback, or `receive` and `run` on separate hosts. For the latter, configure network conditions externally. Run `java -jar target/experiment.jar help` for flags and defaults.

See the [experimental protocol](docs/methodology.md) for metric definitions and interpretation, [validation](docs/validation.md) for previous checks, and the [research draft](docs/Student_Conference.pdf) for the proposed study.
