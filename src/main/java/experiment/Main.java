package experiment;

import experiment.transport.TcpReceiver;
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
            String bind = options.get("bind", "127.0.0.1");
            try (TcpReceiver receiver = new TcpReceiver(bind,
                    options.integer("port", 9000, 1, 65535), timeout)) {
                System.out.println("Listening on " + bind + ":" + receiver.port());
                receiver.serve();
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
                java -jar target/experiment.jar <command> [--option value ...]

                smoke    Send the first 64 KiB over loopback once per setup
                local    Run the corpus over loopback
                receive  Listen for a sender (--bind 127.0.0.1 --port 9000)
                run      Send to a receiver (--host 127.0.0.1 --port 9000)

                Example sender settings
                  --input data/silesia --files xml,dickens --output results/trial.csv
                  --algorithms none,deflate,lz4,zstd,brotli,lzma2
                  --threads 1,2,4 --chunk-bytes 1048576 --warmups 1 --repetitions 5
                  --seed 42 --max-bytes 0 --timeout-ms 300000

                Network labels for run (set the link conditions separately)
                  --network-label NAME --bandwidth-mbps 0 --latency-ms 0 --loss-percent 0
                """);
    }
}
