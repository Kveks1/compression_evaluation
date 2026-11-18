package experiment;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkTest {
    @TempDir Path directory;

    @Test void realLoopbackRecordsOnlyMeasuredRoundsWithCorrectMetricsAndProvenance() throws Exception {
        Path input = directory.resolve("input, with space.bin");
        byte[] data = new byte[80000];
        new Random(42).nextBytes(data);
        Files.write(input, data);
        Path output = directory.resolve("result.csv");
        Main.execute(new String[]{"local", "--input", input.toString(), "--output", output.toString(),
                "--algorithms", "none,deflate", "--threads", "1,3", "--warmups", "1", "--repetitions", "2",
                "--chunk-bytes", "16384", "--max-bytes", "70000"});
        List<String> lines = Files.readAllLines(output);
        assertEquals(9, lines.size()); // 2 codecs x 2 worker counts x 2 measured rounds + header.
        Set<String> identities = new HashSet<>();
        for (String line : lines.subList(1, lines.size())) {
            Map<String, String> row = row(line);
            assertEquals("input, with space.bin", row.get("file"));
            assertEquals("80000", row.get("file_bytes"));
            assertEquals("70000", row.get("original_bytes"));
            assertEquals("true", row.get("sampled"));
            assertEquals("5", row.get("chunks"));
            assertEquals("true", row.get("verified"));
            assertEquals(64, row.get("sha256").length());
            assertTrue(identities.add(row.get("algorithm") + "/" + row.get("threads") + "/" + row.get("iteration")));
            long compress = Long.parseLong(row.get("compression_ns"));
            long transfer = Long.parseLong(row.get("transfer_ns"));
            long decompress = Long.parseLong(row.get("decompression_ns"));
            assertTrue(transfer > 0);
            if (row.get("algorithm").equals("none")) {
                assertEquals(0, compress);
                assertEquals(0, decompress);
            } else assertTrue(compress > 0 && decompress > 0);
            assertEquals(compress + transfer + decompress, Long.parseLong(row.get("phase_total_ns")));
            double bytes = Double.parseDouble(row.get("compressed_bytes"));
            assertEquals(70000 / bytes, Double.parseDouble(row.get("compression_ratio")), 1e-12);
            assertEquals(bytes * 8e9 / transfer, Double.parseDouble(row.get("payload_throughput_bps")), 1e-6);
            assertTrue(Long.parseLong(row.get("wire_bytes")) > bytes);
        }
        Properties metadata = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of(output + ".metadata.properties"))) { metadata.load(reader); }
        assertEquals("complete", metadata.getProperty("status"));
        assertEquals("8", metadata.getProperty("recorded.rows"));
        assertEquals("1", metadata.getProperty("warmups.per.case"));
        assertThrows(IOException.class, () -> Main.execute(new String[]{"local", "--input", input.toString(),
                "--output", output.toString(), "--algorithms", "none"}));
        assertEquals(lines, Files.readAllLines(output));
    }

    @Test void emptyFileIsVerifiedAndHasUndefinedRatio() throws Exception {
        Path input = Files.write(directory.resolve("empty"), new byte[0]);
        Path output = directory.resolve("empty.csv");
        Main.execute(new String[]{"smoke", "--input", input.toString(), "--output", output.toString(),
                "--algorithms", "none,deflate", "--threads", "1"});
        for (String line : Files.readAllLines(output).subList(1, 3)) {
            Map<String, String> row = row(line);
            assertEquals("", row.get("compression_ratio"));
            assertEquals("0", row.get("original_bytes"));
            assertEquals("true", row.get("verified"));
        }
    }

    @Test void rejectsInvalidExperimentParametersAndMissingFiles() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new Options(new String[]{"local", "--loss-percent", "1"}));
        assertThrows(IllegalArgumentException.class, () -> new Options(new String[]{"run", "--threads", "1,01"}).threads());
        assertThrows(IllegalArgumentException.class, () -> new Options(new String[]{"run", "--loss-percent", "NaN"}).number("loss-percent", 100));
        assertThrows(IllegalArgumentException.class, () -> new Options(new String[]{"smoke", "--algorithm", "lz4"}));
        assertThrows(IllegalArgumentException.class, () -> new Options(new String[]{"smoke", "--algorithms", "ans"}).algorithms());
        Files.write(directory.resolve("exists"), new byte[]{1});
        assertThrows(IOException.class, () -> Main.execute(new String[]{"smoke", "--input", directory.toString(), "--files", "missing"}));
    }

    @Test void excessiveChunkCountFailsBeforeProcessingAndRecordsFailure() throws Exception {
        Path input = Files.write(directory.resolve("too-many-chunks"), new byte[16385]);
        Path output = directory.resolve("failed.csv");
        IOException error = assertThrows(IOException.class, () -> Main.execute(new String[]{"local",
                "--input", input.toString(), "--output", output.toString(), "--chunk-bytes", "1",
                "--algorithms", "none", "--threads", "1", "--warmups", "0", "--repetitions", "1"}));
        assertTrue(error.getMessage().contains("16384 chunks"));
        assertEquals(1, Files.readAllLines(output).size());
        Properties metadata = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of(output + ".metadata.properties"))) { metadata.load(reader); }
        assertEquals("failed", metadata.getProperty("status"));
        assertEquals("0", metadata.getProperty("recorded.rows"));
    }

    private static Map<String, String> row(String line) {
        String[] values = line.substring(1, line.length() - 1).split("\",\"", -1);
        assertEquals(CsvResults.COLUMNS.size(), values.length);
        Map<String, String> result = new HashMap<>();
        for (int i = 0; i < values.length; i++) result.put(CsvResults.COLUMNS.get(i), values[i].replace("\"\"", "\""));
        return result;
    }
}
