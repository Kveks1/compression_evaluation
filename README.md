# Compression over TCP

When does a smaller transfer pay for the time spent compressing and decompressing it? This student conference experiment sends Silesia files over TCP, either raw or with Deflate, LZ4, Zstandard, Brotli or LZMA2. The chunk size stays fixed while the worker count changes. Zstandard takes the place of standalone ANS in the draft.

## Try one file

From the project root, build with JDK 21+ and Maven on the machine where the experiment will run. The Brotli dependency includes a platform-specific library.

```sh
mvn package
java -jar target/experiment.jar smoke --files dickens
```

This sends the first 64 KiB of `dickens` over loopback. Each CSV row is one measured transfer whose decoded bytes passed the receiver's SHA-256 check. Use `local` for whole files, or `help` to see how to select codecs, workers and repetitions.

## Try a shaped link

On Linux with iproute2 and ethtool, the following run tries two loss settings on a 10 Mbps link. The script applies the settings in both directions and saves the measurements and queue counters in a fresh `results/netem-*` directory.

```sh
sudo python3 scripts/run_network_matrix.py --files dickens --algorithms none,lz4 --threads 1,2 --bandwidths 10 --latencies 0 --losses 0,1
```

## Look at the timings

```sh
python scripts/analyze_results.py
```

This reads trial CSVs under `results/`, including subfolders, and writes `results/analysis/summary.csv`. Each row gives the repetition count and mean time in nanoseconds for one setup. Size columns report the full source file size (`file_bytes`), the input size used in the trial (`original_bytes`), and the average compressed size across repetitions (`mean_compressed_bytes`). The default time is compression + transfer + decompression. Use `--metric end_to_end_ns` for elapsed time at the sender. To look at a single run, pass its CSV paths and a separate `--output-dir`.

The raw CSVs contain the individual phase timings and byte counts. Git ignores `results/`, including the saved netem runs.
