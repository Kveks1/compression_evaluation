package experiment;

import experiment.transport.TcpReceiver;
import java.io.IOException;
import java.util.concurrent.*;

public final class Main {
    private Main() {}
    public static void main(String[] args) {
        try { execute(args); }
        catch (Exception | LinkageError e) {
            System.err.println("Experiment failed: " + e.getMessage());
            System.exit(1);
        }
    }
    static void execute(String[] args) throws Exception {
        Options options = new Options(args);
        if (options.command.equals("help") || options.command.equals("--help")) { help(); return; }
        int timeout = options.integer("timeout-ms", 300000, 1, Integer.MAX_VALUE);
        if (options.command.equals("receive")) {
            try (TcpReceiver receiver = new TcpReceiver(options.get("bind", "127.0.0.1"),
                    options.integer("port", 9000, 1, 65535), timeout)) {
                Thread shutdown = new Thread(() -> { try { receiver.close(); } catch (IOException ignored) { } });
                Runtime.getRuntime().addShutdownHook(shutdown);
                try {
                    System.out.println("Receiver listening on " + options.get("bind", "127.0.0.1") + ":" + receiver.port());
                    receiver.serve();
                } finally {
                    try { Runtime.getRuntime().removeShutdownHook(shutdown); }
                    catch (IllegalStateException ignored) {
                        // SIGTERM/Ctrl+C already started shutdown and invoked this hook.
                    }
                }
            }
        } else if (options.command.equals("run")) {
            new Benchmark(options).run(options.get("host", "127.0.0.1"), options.integer("port", 9000, 1, 65535));
        } else {
            try (TcpReceiver receiver = new TcpReceiver("127.0.0.1", 0, timeout);
                 ExecutorService executor = Executors.newSingleThreadExecutor()) {
                Future<?> serving = executor.submit(() -> { receiver.serve(); return null; });
                try { new Benchmark(options).run("127.0.0.1", receiver.port()); }
                finally { receiver.close(); }
                serving.get(5, TimeUnit.SECONDS);
            }
        }
    }
    private static void help() {
        System.out.println("""
                Compression transfer experiment (Java 21+)
                java -jar target/experiment.jar <command> [--option value ...]

                smoke    Real TCP loopback check, first 64 KiB of first file; 1 repeat, no warmups
                local    Real TCP loopback experiment (shared JVM/CPU; no network shaping)
                receive  Start receiver; --bind 127.0.0.1 --port 9000 --timeout-ms 300000
                run      Send to receiver; --host 127.0.0.1 --port 9000

                Sender options:
                  --input data/silesia         File or directory (direct children only)
                  --files xml,dickens          Optional exact filenames
                  --output results/NAME.csv   New CSV path; existing files are never overwritten
                  --algorithms none,deflate,lz4,zstd,brotli,lzma2
                  --threads 1,2,4             Worker counts, fixed chunks at every count
                  --chunk-bytes 1048576        Smoke default: 16384
                  --warmups 1 --repetitions 5  Per file/codec/worker configuration
                  --seed 2026                 Reproducible shuffled trial order
                  --max-bytes 0               0 = whole file; positive = prefix, marked sampled
                  --timeout-ms 300000          Network operation deadline

                External run labels (these DO NOT shape the network):
                  --network-label NAME --bandwidth-mbps 0 --latency-ms 0 --loss-percent 0
                Use scripts/run_network_matrix.py on Linux for actual tc/netem conditions.
                Zstd is an ANS-based complete codec, not a standalone ANS implementation.
                All measurements require exact SHA-256 reconstruction at the receiver.
                """);
    }
}
