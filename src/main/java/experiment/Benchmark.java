package experiment;

import compression.*;
import experiment.transport.TransferClient;
import experiment.transport.TransferResult;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;

final class Benchmark {
    private record Case(String algorithm, int threads) {}
    private static final int MAX_INPUT_BYTES = 256 * 1024 * 1024;
    private final Options options;
    Benchmark(Options options) { this.options = options; }

    void run(String host, int port) throws IOException {
        boolean smoke = options.command.equals("smoke");
        List<String> algorithms = options.algorithms();
        List<Integer> workers = options.threads();
        int chunkBytes = options.integer("chunk-bytes", smoke ? 16384 : 1048576, 1, 16 * 1024 * 1024);
        int warmups = options.integer("warmups", smoke ? 0 : 1, 0, 10000);
        int repetitions = options.integer("repetitions", smoke ? 1 : 5, 1, 10000);
        int maxBytes = options.integer("max-bytes", smoke ? 65536 : 0, 0, MAX_INPUT_BYTES);
        int timeout = options.integer("timeout-ms", 300000, 1, Integer.MAX_VALUE);
        long seed = options.seed();
        double bandwidth = options.number("bandwidth-mbps", 1_000_000);
        double latency = options.number("latency-ms", 3_600_000);
        double loss = options.number("loss-percent", 100);
        String network = options.get("network-label", options.command.equals("run") ? "external-uncontrolled" : "loopback");
        Path input = options.path("input", "data/silesia");
        List<Path> files = inputFiles(input, smoke);
        String runId = UUID.randomUUID().toString();
        Path output = options.path("output", "results/" + options.command + "-" + runId + ".csv");
        Path metadataPath = Path.of(output + ".metadata.properties");
        if (Files.exists(output) || Files.exists(metadataPath))
            throw new IOException("Output already exists; choose a new --output path: " + output);
        Properties metadata = metadata(host, port, runId, seed, chunkBytes, warmups, repetitions, algorithms, workers);
        metadata.setProperty("input", input.toString());
        metadata.setProperty("files", files.toString());
        metadata.setProperty("max.bytes", Integer.toString(maxBytes));
        metadata.setProperty("network.label", network);
        metadata.setProperty("network.bandwidth.mbps", Double.toString(bandwidth));
        metadata.setProperty("network.latency.ms", Double.toString(latency));
        metadata.setProperty("network.loss.percent", Double.toString(loss));
        metadata.setProperty("status", "running");
        List<Case> cases = new ArrayList<>();
        for (String algorithm : algorithms) {
            Algorithms.create(algorithm); // Fail on missing native libraries before collecting measurements.
            for (int threads : workers) cases.add(new Case(algorithm, threads));
        }
        int recorded = 0;
        try (CsvResults csv = new CsvResults(output)) {
            saveMetadata(metadataPath, metadata, true);
            Random random = new Random(seed);
            for (Path file : files) {
                long fileBytes = Files.size(file);
                long requested = maxBytes == 0 ? fileBytes : Math.min(fileBytes, maxBytes);
                if (requested > MAX_INPUT_BYTES) throw new IOException("Input exceeds 256 MiB limit: " + file);
                if (Math.max(1, (requested + chunkBytes - 1) / chunkBytes) > 16384)
                    throw new IOException("Input needs more than 16384 chunks; increase --chunk-bytes: " + file);
                byte[] raw;
                try (InputStream stream = Files.newInputStream(file)) { raw = stream.readNBytes((int) requested); }
                if (raw.length != requested) throw new IOException("Input changed while reading: " + file);
                byte[] hash = sha256(raw);
                List<byte[]> chunks = split(raw, chunkBytes);
                List<Integer> sizes = chunks.stream().map(c -> c.length).toList();
                // Fixed boundaries for every worker count isolate parallelism from dictionary size.
                for (int iteration = -warmups; iteration < repetitions; iteration++) {
                    List<Case> order = new ArrayList<>(cases);
                    Collections.shuffle(order, random);
                    for (Case item : order) {
                        CompressionAlgorithm codec = Algorithms.create(item.algorithm());
                        long started = System.nanoTime();
                        boolean rawTransfer = item.algorithm().equals("none");
                        List<byte[]> encoded = rawTransfer ? chunks : ChunkProcessor.compress(chunks, codec, item.threads());
                        long compressionNs = rawTransfer ? 0 : System.nanoTime() - started;
                        TransferResult transfer = TransferClient.send(host, port, timeout, item.algorithm(),
                                item.threads(), encoded, sizes, hash);
                        long endToEndNs = System.nanoTime() - started;
                        long compressedBytes = encoded.stream().mapToLong(c -> c.length).sum();
                        if (transfer.originalBytes() != raw.length || !transfer.sha256().equals(HexFormat.of().formatHex(hash)))
                            throw new IOException("Receiver integrity result does not match input: " + file);
                        if (iteration >= 0) {
                            long phaseTotal = compressionNs + transfer.transferNanos() + transfer.decompressionNanos();
                            csv.write(List.of(1, runId, Instant.now(), options.command, network, bandwidth, latency, loss,
                                    seed, file.getFileName(), fileBytes, raw.length, raw.length < fileBytes, item.algorithm(),
                                    codec.configuration(), item.threads(), chunkBytes, chunks.size(), iteration + 1,
                                    compressionNs, transfer.transferNanos(), transfer.decompressionNanos(), phaseTotal,
                                    endToEndNs, compressedBytes, transfer.wireBytes(), ratio(raw.length, compressedBytes),
                                    rate(compressedBytes, transfer.transferNanos()), rate(raw.length, transfer.transferNanos()),
                                    rate(raw.length, endToEndNs), transfer.sha256(), true));
                            recorded++;
                            System.out.printf(Locale.ROOT, "%s %-7s workers=%d repeat=%d ratio=%s e2e=%.3f ms verified%n",
                                    file.getFileName(), item.algorithm(), item.threads(), iteration + 1,
                                    ratio(raw.length, compressedBytes), endToEndNs / 1e6);
                        }
                    }
                }
            }
            metadata.setProperty("status", "complete");
        } catch (IOException | RuntimeException | LinkageError e) {
            metadata.setProperty("status", "failed");
            metadata.setProperty("failure", e.toString());
            throw e;
        } finally {
            metadata.setProperty("recorded.rows", Integer.toString(recorded));
            metadata.setProperty("finished.utc", Instant.now().toString());
            if (Files.exists(metadataPath)) saveMetadata(metadataPath, metadata, false);
        }
        System.out.println("Saved " + recorded + " verified measurements to " + output);
    }

    private List<Path> inputFiles(Path input, boolean smoke) throws IOException {
        List<Path> files;
        if (Files.isRegularFile(input)) files = List.of(input);
        else if (Files.isDirectory(input)) {
            try (var stream = Files.list(input)) { files = stream.filter(Files::isRegularFile).sorted().toList(); }
        } else throw new IOException("Input does not exist: " + input);
        String selection = options.get("files", "");
        if (!selection.isEmpty()) {
            List<String> wanted = options.list("files", "");
            Set<String> found = new HashSet<>();
            files = files.stream().filter(p -> wanted.contains(p.getFileName().toString())).toList();
            for (Path file : files) found.add(file.getFileName().toString());
            if (!found.containsAll(wanted)) throw new IOException("Some --files were not found in " + input + ": " + wanted);
        } else if (smoke && !files.isEmpty()) files = List.of(files.getFirst());
        if (files.isEmpty()) throw new IOException("No input files selected: " + input);
        return files;
    }

    static List<byte[]> split(byte[] raw, int chunkBytes) {
        if (chunkBytes < 1) throw new IllegalArgumentException("Chunk size must be positive");
        List<byte[]> chunks = new ArrayList<>();
        for (int offset = 0; offset < raw.length; offset += Math.min(chunkBytes, raw.length - offset))
            chunks.add(Arrays.copyOfRange(raw, offset, offset + Math.min(chunkBytes, raw.length - offset)));
        if (chunks.isEmpty()) chunks.add(new byte[0]);
        return chunks;
    }
    private static byte[] sha256(byte[] raw) {
        try { return MessageDigest.getInstance("SHA-256").digest(raw); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    private static String ratio(long original, long compressed) {
        return original == 0 || compressed == 0 ? "" : Double.toString((double) original / compressed);
    }
    private static double rate(long bytes, long ns) { return ns <= 0 ? 0 : bytes * 8.0e9 / ns; }
    private Properties metadata(String host, int port, String id, long seed, int chunk, int warmups,
                                int repetitions, List<String> algorithms, List<Integer> workers) {
        Properties p = new Properties();
        p.setProperty("schema.version", "1");
        p.setProperty("run.id", id);
        p.setProperty("started.utc", Instant.now().toString());
        p.setProperty("mode", options.command);
        p.setProperty("receiver", host + ":" + port);
        for (String key : List.of("java.version", "java.vm.name", "java.vendor", "os.name", "os.version", "os.arch"))
            p.setProperty(key, System.getProperty(key, "unknown"));
        p.setProperty("available.processors", Integer.toString(Runtime.getRuntime().availableProcessors()));
        p.setProperty("max.heap.bytes", Long.toString(Runtime.getRuntime().maxMemory()));
        p.setProperty("jvm.arguments", ManagementFactory.getRuntimeMXBean().getInputArguments().toString());
        p.setProperty("seed", Long.toString(seed));
        p.setProperty("chunk.bytes", Integer.toString(chunk));
        p.setProperty("warmups.per.case", Integer.toString(warmups));
        p.setProperty("repetitions.per.case", Integer.toString(repetitions));
        p.setProperty("algorithms", algorithms.toString());
        p.setProperty("threads", workers.toString());
        p.setProperty("codec.versions", "lz4-java=1.12.0;brotli4j=1.24.0;xz=1.12;zstd-jni=1.5.7-19;deflate=JDK");
        for (String idAlgorithm : algorithms)
            p.setProperty("codec." + idAlgorithm, Algorithms.create(idAlgorithm).configuration());
        p.setProperty("network.parameters", "labels only; external network shaping required; zero bandwidth means unspecified/unlimited");
        p.setProperty("timing", "nanoTime; transfer includes payload ACK RTT; end-to-end includes connection and receiver validation; excludes input IO/chunking/sender hashing");
        return p;
    }
    private static void saveMetadata(Path file, Properties metadata, boolean create) throws IOException {
        try (Writer writer = Files.newBufferedWriter(file, create ? StandardOpenOption.CREATE_NEW : StandardOpenOption.TRUNCATE_EXISTING)) {
            metadata.store(writer, "Compression experiment provenance; partial rows remain usable if status=failed");
        }
    }
}
