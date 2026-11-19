# Experimental protocol

Sections 3–5 and Figure 1 of [the conference draft](Student_Conference.pdf) describe two comparisons. For RQ1 we time each codec against sending the same file raw. For RQ2 we compare one worker with several workers for the same codec, file and network condition.

## One trial

1. Read one Silesia file, hash it with SHA-256 and split it into chunks before starting the timer. The normal run uses all 12 complete files in `data/silesia/`. A positive `--max-bytes` selects a prefix, and the CSV marks shortened files with `sampled=true`.
2. Compress the chunks on the sender. Every worker count uses the same boundaries, so adding a worker cannot change the compression history. Each chunk is an independent stream. A file with two chunks can use at most two workers.
3. Send the chunks in order over a fresh TCP connection. Each trial runs on its own. The uncompressed control (`none`) sends the same chunks with the same framing and skips both codec steps. We repeat it at each worker setting to get a matched raw transfer.
4. The receiver acknowledges the complete payload, decompresses with the selected worker count, then checks the reconstructed length and SHA-256. Only verified trials enter the CSV.

The CLI fixes each codec's settings for the whole experiment. **Zstandard deliberately replaces the draft's standalone ANS entry.** Its results are labelled `zstd`.

Use the corpus bytes as distributed. Line-ending conversion changes the input size and can change the measured ratio. The repository's checkout rules preserve the published inputs, including the CRLF endings in `dickens` and `webster`. [Silesia file sizes and checksums](https://www.mattmahoney.net/dc/silesia.html)

| Codec | Configuration |
| --- | --- |
| Deflate | JDK Deflater, level 6, zlib wrapper |
| LZ4 | Fast compressor, LZ4 frame with a 4 MiB block limit |
| Zstandard | Level 3, Zstandard frame |
| Brotli | Quality 11, window 22, generic mode |
| LZMA2 | Preset 6, 8 MiB dictionary, raw LZMA2 |

For each file the sender shuffles the codec/worker order within each warmup and measured round. The default is one warmup followed by five measured rounds with 1, 2 and 4 workers and 1 MiB chunks. These are study choices. In particular, Brotli quality 11 spends considerable time encoding, and the worker comparison includes creating and joining the workers. The OS schedules them across the available CPUs.

## What the measurements mean

| CSV field | Measurement |
| --- | --- |
| `compression_ratio` | Original file or prefix bytes divided by compressed payload bytes (Definition 1). A value of 2 means the payload is half the original size. Empty inputs have no ratio. |
| `compression_ns`, `decompression_ns` | Wall time for the codec phase on its respective node, including worker overhead. Both are zero for the raw control. |
| `transfer_ns` | Sender time from writing the frame through receiving the payload acknowledgement. The return path adds some time, especially on short transfers. This convention lets both timestamps use one clock. |
| `payload_throughput_bps` | Transmitted payload bits divided by transfer seconds (Definition 2). The numerator counts each payload byte once. TCP retransmissions affect the elapsed time. |
| `phase_total_ns` | Compression + transfer + decompression. This is the paper's end-to-end measure and the default for comparisons. |
| `end_to_end_ns` | Sender elapsed time from starting compression through the final verified response. Use `--metric end_to_end_ns` to include connection setup, integrity checking and control messages in the comparison. |

Each payload acknowledgement is sent before decoding starts, so its return trip can overlap receiver work. The CSV also records `goodput_bps` (original bits per transfer second), `end_to_end_goodput_bps` (original bits per verified elapsed second) and `wire_bytes` (forward application bytes including framing). Measuring link-layer traffic would require a packet capture.

## Varying the network

Figure 1 varies bandwidth, latency and packet loss. The draft cites 0–2% loss and 5% stress tests without prescribing a grid. Our defaults are 10, 100 and 1000 Mbps, 0 and 20 ms added one-way delay, and 0, 0.1, 0.5, 1, 2 and 5% loss. The 0% case gives a control at each bandwidth and delay.

`scripts/run_network_matrix.py` uses separate Linux network namespaces for the sender, router and receiver. The router applies the rate cap, delay and independent random loss once in each direction with `tc netem`. This also affects TCP acknowledgements. The configured delay adds about twice that value to the RTT. TCP handles retransmission. The router's qdisc counters record observed drops for each condition. The seed repeats the Java trial order. Packet losses are stochastic.

Build the JAR on Linux. The matrix needs root, iproute2 and ethtool. Try a small run first. Add `--dry-run` to preview the commands on any OS.

```sh
sudo python3 scripts/run_network_matrix.py --output-dir results/netem-pilot \
    --bandwidths 100 --latencies 10 --losses 0,1 --files dickens \
    --threads 1,2 --chunk-bytes 65536 --max-bytes 262144 --warmups 1 --repetitions 3
```

To run the default grid over the complete corpus and summarize it:

```sh
sudo python3 scripts/run_network_matrix.py --output-dir results/netem-study
python3 scripts/analyze_results.py results/netem-study/*.csv --output-dir results/netem-study-analysis
```

Namespaces share host CPU and memory. Record the CPU, kernel, JVM, TCP settings and other load when reporting results. On separate hosts, apply shaping independently and record both environments. Passing bandwidth or loss labels to Java only records metadata.

## Reading the results

- `summary.csv` groups repeats by run, input hash, codec settings, worker count, chunking and network condition. It gives the mean of each phase, ratio and payload throughput across trials, plus the mean, median, sample standard deviation and descriptive 95% interval for the selected time measure.
- `comparisons.csv` gives mean raw time divided by mean codec time. Values above one favour compression. `thread_comparisons.csv` uses the one-worker time for that codec as its reference. The raw control has no worker scaling to measure.
- `observations.md` shows outcomes across sampled loss levels. A supported win requires the interval for mean time saved to lie above zero. Treat the lowest winning sampled loss as a candidate for finer measurements. Higher losses can give mixed outcomes.

Intervals use independent-sample standard errors and conservative degrees of freedom. One repeat gives no uncertainty estimate. Serial runs may share JVM, thermal or scheduling effects, and testing many conditions increases the chance of a spurious win. Compare scans only across runs from the same experiment and environment. Use a pilot to decide how many repeats and which loss levels the final study needs.
