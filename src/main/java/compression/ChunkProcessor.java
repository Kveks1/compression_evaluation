package compression;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Chunk-level parallelism, preserving input order. Built-in codecs are stateless per call. */
public final class ChunkProcessor {
    private ChunkProcessor() {}

    public static List<byte[]> compress(List<byte[]> raw, CompressionAlgorithm codec, int workers)
            throws IOException {
        Objects.requireNonNull(codec, "codec");
        return process(raw, workers, (data, index) -> codec.compress(data));
    }

    /** Individual bounds ensure the sum of declared chunk sizes also bounds total output. */
    public static List<byte[]> decompress(List<byte[]> encoded, CompressionAlgorithm codec,
                                          int workers, List<Integer> maxBytesPerChunk) throws IOException {
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(encoded, "encoded");
        var bounds = List.copyOf(maxBytesPerChunk);
        if (bounds.size() != encoded.size() || bounds.stream().anyMatch(limit -> limit < 0)) {
            throw new IllegalArgumentException("Each encoded chunk requires a non-negative decoded bound");
        }
        return process(encoded, workers, (data, index) -> codec.decompress(data, bounds.get(index)));
    }

    private static List<byte[]> process(List<byte[]> chunks, int workers, Operation operation)
            throws IOException {
        Objects.requireNonNull(chunks, "chunks");
        if (workers < 1 || workers > 64) {
            throw new IllegalArgumentException("Worker count must be between 1 and 64");
        }
        chunks.forEach(chunk -> Objects.requireNonNull(chunk, "chunk"));
        var output = new ArrayList<byte[]>(chunks.size());
        if (workers == 1 || chunks.size() <= 1) {
            for (int i = 0; i < chunks.size(); i++) {
                output.add(operation.apply(chunks.get(i), i));
            }
            return output;
        }
        var executor = Executors.newFixedThreadPool(Math.min(workers, chunks.size()));
        var futures = new ArrayList<Future<byte[]>>(chunks.size());
        try {
            for (int i = 0; i < chunks.size(); i++) {
                int index = i;
                byte[] chunk = chunks.get(i);
                futures.add(executor.submit(() -> operation.apply(chunk, index)));
            }
            for (Future<byte[]> future : futures) {
                output.add(future.get());
            }
            return output;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Chunk processing interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IOException("Chunk processing failed", e.getCause());
        } finally {
            futures.forEach(future -> future.cancel(true));
            executor.shutdownNow();
        }
    }

    @FunctionalInterface
    private interface Operation {
        byte[] apply(byte[] data, int index) throws IOException;
    }
}
