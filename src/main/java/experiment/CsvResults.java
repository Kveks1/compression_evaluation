package experiment;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

final class CsvResults implements AutoCloseable {
    static final List<String> COLUMNS = List.of("schema_version", "run_id", "timestamp_utc", "mode", "network_label",
            "bandwidth_mbps", "latency_ms", "loss_percent", "seed", "file", "file_bytes", "original_bytes", "sampled",
            "algorithm", "configuration", "threads", "chunk_bytes", "chunks", "iteration", "compression_ns",
            "transfer_ns", "decompression_ns", "phase_total_ns", "end_to_end_ns", "compressed_bytes", "wire_bytes",
            "compression_ratio", "payload_throughput_bps", "goodput_bps", "end_to_end_goodput_bps", "sha256", "verified");
    private final BufferedWriter writer;
    CsvResults(Path output) throws IOException {
        Path parent = output.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        write(COLUMNS);
    }
    void write(List<?> row) throws IOException {
        if (row.size() != COLUMNS.size()) throw new IllegalArgumentException("Invalid CSV column count");
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) writer.write(',');
            String value = Objects.toString(row.get(i), "");
            writer.write('"');
            writer.write(value.replace("\"", "\"\""));
            writer.write('"');
        }
        writer.newLine();
        writer.flush();
    }
    @Override public void close() throws IOException { writer.close(); }
}
