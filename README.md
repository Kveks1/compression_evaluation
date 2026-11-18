# Compression network experiment

Compare Deflate, LZ4, Zstandard, Brotli, and LZMA2 against an uncompressed baseline over real TCP. Every transfer is verified with SHA-256 and recorded for later analysis.

## Build and run

Requires JDK 21+, Maven 3.8+, and Python 3.10+ for the scripts. Run commands from the repository root. In IntelliJ, select an installed JDK 21+ and reload Maven.

```sh
mvn clean verify
java -jar target/experiment.jar smoke --output results/smoke.csv
```

`smoke` checks all six modes with 1 and 2 workers on the first 64 KiB of one file. For a full local experiment, use `local`; for available options, use `help`. Loopback runs check functionality and local performance; controlled network measurements require separate hosts or the Linux network script.

For separate hosts, start the receiver, then run the sender:

```sh
java -Xmx2g -jar target/experiment.jar receive --bind 192.168.10.2 --port 9000
java -Xmx2g -jar target/experiment.jar run --host 192.168.10.2 --output results/experiment.csv
```

The sender defaults to all files in `data/silesia/`, all six modes, 1/2/4 workers, 1 MiB chunks, one warmup and five measured repetitions. Use `--input PATH` for another file or directory, or `--files xml,dickens` to select files. Output paths must be new; choose a different filename for each run.

The JAR includes codec dependencies; the corpus stays external. Build on the operating system where the JAR will run so Brotli's native library matches. Windows may require the Microsoft Visual C++ runtime.

## Results and analysis

Every run writes:

- A CSV with one row per measured trial: timings, sizes, compression ratio, throughput, file hash, algorithm settings, workers, chunks, repetition, and network labels.
- A `.csv.metadata.properties` sidecar recording the environment, options, and completion status. Completed rows remain available if a run fails.

```sh
python scripts/analyze_results.py results/smoke.csv --output-dir results/smoke-analysis
```

The analyzer produces `summary.csv`, `comparisons.csv`, `thread_comparisons.csv`, and `observations.md`. Raw and summary CSVs can be imported into Excel, pandas, or plotting tools. The smoke run has one repetition, so it cannot estimate uncertainty; use repeated experiment runs for that.

Keep raw CSVs and their metadata together. `results/` is excluded from Git; back up valuable runs separately. Network labels alone do not change bandwidth, latency, or loss. See [methodology](docs/methodology.md) for controlled Linux campaigns, metric definitions, and interpretation.

## Layout and cleanup

```text
src/main/java/    Compression, benchmark runner, and TCP transport
src/test/java/    Java tests
scripts/         Network campaigns, CSV analysis, and Python tests
data/silesia/    Benchmark corpus
docs/            Methodology, validation notes, and research draft
results/         Raw measurements and analysis (local)
target/          Rebuildable Maven output (local)
```

`experiment.Main` is the only entry point. Maven recreates `target/` during builds; its classes, reports, and intermediate JARs are build files. After using the executable, `mvn clean` removes them, including the JAR, while keeping `results/` and `data/`. Rebuild with `mvn clean verify` when needed.

Python tests: `python -B -m unittest discover -s scripts/tests -v`.

See [validation](docs/validation.md) for recorded checks and [the research draft](docs/Student_Conference.pdf) for the proposed study.
