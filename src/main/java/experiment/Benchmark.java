package experiment;

import compression.*;
import experiment.transport.TransferClient;
import experiment.transport.TransferResult;
import java.io.*;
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
        // The trial CSV already has the file, codec, worker and network settings.
        Properties metadata = new Properties();
        metadata.setProperty("run.id", runId);
        metadata.setProperty("input", input.toString());
        metadata.setProperty("warmups.per.case", Integer.toString(warmups));
        metadata.setProperty("repetitions.per.case", Integer.toString(repetitions));
        metadata.setProperty("java.version", System.getProperty("java.version"));
        metadata.setProperty("status", "running");
        List<Case> cases = new ArrayList<>();
        for (String algorithm : algorithms) {
            for (int threads : workers) cases.add(new Case(algorithm, threads));
        }
        int recorded = 0;
        boolean createdMetadata = false;
        try (CsvResults csv = new CsvResults(output)) {
            saveMetadata(metadataPath, metadata, true);
            createdMetadata = true;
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
                // Keep the chunk boundaries fixed so extra workers get the same compression history.
                for (int iteration = -warmups; iteration < repetitions; iteration++) {
                    List<Case> order = new ArrayList<>(cases);
                    Collections.shuffle(order, random);
                    for (Case item : order) {
                        Codec codec = Codec.fromId(item.algorithm());
                        boolean rawTransfer = item.algorithm().equals("none");
                        // The raw control sends the existing chunks and incurs no codec time on either node.
                        long started = System.nanoTime();
                        List<byte[]> encoded = rawTransfer ? chunks : ChunkProcessor.compress(chunks, codec, item.threads());
                        long compressionNs = rawTransfer ? 0 : System.nanoTime() - started;
                        TransferResult transfer = TransferClient.send(host, port, timeout, item.algorithm(),
                                item.threads(), encoded, sizes, hash);
                        long endToEndNs = System.nanoTime() - started;
                        long compressedBytes = encoded.stream().mapToLong(c -> c.length).sum();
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
            if (createdMetadata) saveMetadata(metadataPath, metadata, false);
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
    private static void saveMetadata(Path file, Properties metadata, boolean create) throws IOException {
        try (Writer writer = Files.newBufferedWriter(file, create ? StandardOpenOption.CREATE_NEW : StandardOpenOption.TRUNCATE_EXISTING)) {
            metadata.store(writer, "Run notes");
        }
    }
}
