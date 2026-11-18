# Experimental protocol and draft decisions

This implementation follows the sender -> controlled TCP network -> receiver design in the report draft. The draft contains research questions and proposed methods, not completed results. The software does not manufacture an answer to either research question.

## Algorithms and processing

The comparison includes an uncompressed `none` baseline, Deflate, LZ4, Zstandard, Brotli, and LZMA2. The draft's ANS entry is implemented by the project's existing Zstandard dependency, and is always reported as `zstd`. Zstandard combines FSE, an ANS-based entropy coder, with Huffman coding and sequence compression; measurements of Zstandard must not be presented as measurements of standalone ANS. See [RFC 8878, sections 3 and 4](https://www.rfc-editor.org/rfc/rfc8878.html).

Codec settings are fixed for the command-line experiments and recorded in every CSV row. This compares the selected configurations, not the best achievable settings of every algorithm. Brotli's default quality is deliberately expensive; choose and justify a common tuning policy before making broad algorithm rankings.

| ID | Implementation | Default configuration |
| --- | --- | --- |
| `none` | Uncompressed baseline | Same chunking and framing |
| `deflate` | JDK Deflater, zlib wrapper | Level 6 |
| `lz4` | lz4-java 1.12.0, LZ4 frame | Fast compressor, 4 MiB frame block limit |
| `zstd` | zstd-jni 1.5.7-19 | Level 3 |
| `brotli` | Brotli4j 1.24.0 | Quality 11, window 22 |
| `lzma2` | XZ for Java 1.12, raw LZMA2 | Preset 6, 8 MiB dictionary |

Codec constructors expose other levels for library use; the CLI uses fixed defaults on both endpoints. LZMA2 is a raw stream with dictionary configuration supplied by the implementation. Brotli4j was updated from 1.23.0 to 1.24.0 according to its [upstream decoder advisory](https://github.com/hyperxpro/Brotli4j/security/advisories/GHSA-x524-jrqf-vwq6).

Multithreading means independent, ordered chunks processed by a worker pool. Use the same `--chunk-bytes` value at every thread count, including one thread, so changing worker count does not also change compression history. This tests application-level chunk parallelism, not the native codec's internal multithreading. Small files may contain fewer chunks than requested workers. Worker count is not CPU pinning; record the available physical/logical cores and concurrent load. The uncompressed baseline uses the same framing and network path.

Files are read and split before the timed experiment. Sender hashing is also outside the timed interval. Each transfer reconstructs the original bytes in order and verifies their SHA-256 digest. Prefix sampling with `--max-bytes` is for smoke tests; the CSV records the full file size, tested size, and sampled flag. A sampled run cannot stand in for a full-corpus result.

Each file gets warmup rounds followed by measured rounds, with codec/worker order shuffled in every round using the recorded seed. Each transfer opens a fresh TCP connection. The receiver writes no payloads to disk. Input directories include regular files directly inside them, sorted by name. All 12 files in `data/silesia/` are used by default in `run` and `local`.

The receiver processes one trial at a time. Limits are 256 MiB original data per transfer, 16 MiB original data per chunk, 16384 chunks, and 64 workers. The default connection/read/write deadline is 300000 ms (`--timeout-ms`). Use the receiver within the controlled experiment network. Worker pools, fixed LZ4 frame buffers, and per-worker LZMA2 dictionaries contribute to measured cost and memory use; choose workers appropriate for available memory.

## Timing and units

The `none` baseline sends and verifies existing chunks without copying through a codec or creating a worker pool. Its compression and decompression times are zero. It is repeated at every worker setting for matched controls, but raw transfer itself does not use those workers.

All times are monotonic durations in nanoseconds, not timestamps subtracted across two computers.

| Field | Definition |
| --- | --- |
| `compression_ns` | Sender wall time spent compressing the chunks, including worker orchestration. |
| `transfer_ns` | Sender duration through the receiver's payload-received acknowledgement; includes application framing and the acknowledgement path, excludes receiver decompression. |
| `decompression_ns` | Receiver wall time spent decoding chunks; final integrity verification is outside this phase. |
| `phase_total_ns` | Sum of compression, transfer, and decompression durations. |
| `end_to_end_ns` | Sender wall time from compression start through final verified receiver response; includes connection/control overhead and receiver integrity checking. |
| `compressed_bytes` | Codec payload bytes across all chunks. |
| `compression_ratio` | Original bytes / compressed payload bytes. Values above 1 indicate a smaller payload. |
| `payload_throughput_bps` | Compressed payload bits / transfer seconds. |
| `goodput_bps` | Original useful bits / transfer seconds. |
| `end_to_end_goodput_bps` | Original useful bits / end-to-end seconds. |
| `wire_bytes` | Forward application protocol bytes, including framing. This excludes TCP/IP/link headers, ACK packets, and retransmitted network bytes. |

Compression ratio is blank for empty input. Nanosecond units do not imply nanosecond precision. Duration measurements do not require synchronized clocks across hosts.

Rows also record run ID, timestamp, file sizes/hash, sampling status, codec configuration, workers, chunks, iteration, seed, and network labels. The `.csv.metadata.properties` sidecar records sender JVM/OS/heap/processors, versions, options, and completion status. Capture the receiver environment separately when running on different machines. Failed runs preserve completed rows and mark the sidecar `status=failed`; output paths cannot overwrite previous runs.

The report's definition of end-to-end time most directly corresponds to `phase_total_ns`. The analyzer defaults to the measured `end_to_end_ns`; use `--metric phase_total_ns` to analyze the phase sum and identify the chosen measure in the report. The phase sum is not an identity for elapsed wall time: receiver decompression can overlap the returning payload acknowledgement, while other control and verification work appears only in the end-to-end duration. Do not describe either application byte count as a packet capture measurement.

## Network conditions

Java network options are metadata labels; they do not impose bandwidth, latency, or packet loss. The built-in loopback run tests functionality and local timing only. Windows loopback timings cannot establish loss thresholds.

`scripts/run_network_matrix.py` creates three private Linux network namespaces: sender, router, and receiver. Two veth pairs join them, and the router applies `tc netem` to each outgoing interface. Each direction therefore sees its specified rate cap, independent random loss, and one-way delay once. The nominal extra RTT is twice `--latencies`; the rate applies separately in each direction. TCP retransmission and congestion control remain the Linux TCP implementation's responsibility.

The middle-router placement keeps delay and loss away from the sending application's own egress queue. The [netem manual](https://man7.org/linux/man-pages/man8/tc-netem.8.html) warns that sender-side TCP Small Queues can distort TCP performance experiments. Packet segmentation/coalescing offloads are disabled on all four veth endpoints. Netem's clock resolution, queue capacity, host scheduling, and rate emulation still limit fidelity; targets are not claims of exact achieved packet loss or bandwidth. The script saves per-condition qdisc counters to inspect drops and backlog. Its seed controls Java trial ordering; netem random loss is stochastic and is not promised to replay the same drop pattern.

Namespaces isolate network stacks and interfaces. The script only creates and deletes its own namespaces, uses private routes inside them, and does not alter host routes or host interface qdiscs. Cleanup terminates the receiver and removes the namespaces on normal completion or failure. See the [network namespace documentation](https://man7.org/linux/man-pages/man8/ip-netns.8.html). Real execution requires Linux, root privileges, Python 3, Java, iproute2, and ethtool. A compatible Linux VM is suitable; WSL installations need namespace, veth, forwarding, and netem support.

## Running a campaign

Build `target/experiment.jar` first. Preview one small condition without executing system commands:

```sh
python scripts/run_network_matrix.py --dry-run --bandwidths 100 --latencies 10 --losses 0,1 --files dickens --threads 1,2 --max-bytes 262144 --warmups 0 --repetitions 1
```

Run a small Linux validation campaign before a full study:

```sh
sudo python3 scripts/run_network_matrix.py --bandwidths 100 --latencies 10 --losses 0,1 --files dickens --threads 1,2 --max-bytes 262144 --warmups 0 --repetitions 1 --output-dir results/netem-smoke
```

Run the complete proposed grid without prefix sampling:

```sh
sudo python3 scripts/run_network_matrix.py --output-dir results/netem-study --bandwidths 10,100,1000 --latencies 0,20 --losses 0,0.1,0.5,1,2,5 --threads 1,2,4 --warmups 1 --repetitions 5
python3 scripts/analyze_results.py results/netem-study/*.csv --output-dir results/netem-study-analysis
```

This grid is intentionally substantial: 36 network conditions times 12 files times 6 algorithms times 3 worker counts times warmups and repetitions. Brotli quality 11 can make it slow. The matrix driver permits up to 30 minutes per TCP connection by default because high-loss conditions can be slow; reduce `--timeout-ms` for a quick validation or increase it for longer transfers. Increase repetitions after a pilot study; five repetitions are a starting configuration, not a power analysis. Save the raw CSVs, metadata sidecars, `matrix.json`, receiver log, and qdisc counters together.

## Analysis and conclusions

`scripts/analyze_results.py` writes `summary.csv`, `comparisons.csv`, `thread_comparisons.csv`, and `observations.md`. Means, medians, sample standard deviations, and descriptive 95% Student-t intervals are calculated per run/file hash/configuration/worker count/chunk size/network condition. A single repetition has no estimated variance or confidence interval. Duplicate rows, unverified transfers, unsupported schema versions, and invalid timings are rejected. The thread comparison holds codec, configuration, chunk size, and input fixed and reports speedup relative to one worker, directly supporting RQ2.

Baseline comparisons use the same run and input hash. Speedup is mean baseline time divided by mean compressed time. A conservative independent-sample interval for time saved distinguishes supported wins, supported losses, and inconclusive comparisons; there is no assumed pairing between different algorithms' repetitions. The intervals assume independent observations, do not correct for multiple comparisons, and cannot remove JVM, thermal, scheduling, or serial-correlation effects. Warmups and shuffled execution order help but do not establish independence.

Loss scans report the lowest *sampled* loss target with a supported win. They do not interpolate an exact crossing, assume monotonic behavior, or combine different files into a universal threshold. Combining CSVs from different runs is intended only for a controlled campaign on the same environment; compare hardware/Java metadata before interpreting the scan. Report counterexamples and uncertain intervals, then refine the sampled grid around candidate crossings.

For a final report, add the actual machine specification, OS/kernel, JVM, CPU governor/power state, codec versions/settings, chunk size, TCP congestion-control algorithm, receiver/sender placement, warmup policy, number of repetitions, corpus provenance/checksums, and limitations. A single-machine namespace experiment shares CPU and memory between endpoints; repeat on separate hosts if the intended claim concerns distributed deployment. Preserve the distinction between tested thread counts and CPU-core allocation.
