package compression;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ChunkProcessorTest {
    @Test
    void everyCodecPreservesChunkOrderWithMultipleWorkers() throws IOException {
        List<byte[]> chunks = List.of(new byte[] {1, 2, 3}, new byte[0], new byte[] {4, 5});
        for (String id : Algorithms.ids()) {
            var codec = Algorithms.create(id);
            var compressed = ChunkProcessor.compress(chunks, codec, 3);
            var decoded = ChunkProcessor.decompress(compressed, codec, 3, List.of(3, 0, 2));
            assertEquals(chunks.size(), decoded.size());
            for (int i = 0; i < chunks.size(); i++) {
                assertArrayEquals(chunks.get(i), decoded.get(i), id);
            }
        }
    }

    @Test
    void separateWorkersActuallyRunConcurrently() throws IOException {
        var bothStarted = new CountDownLatch(2);
        var threads = ConcurrentHashMap.<Long>newKeySet();
        var codec = new CompressionAlgorithm() {
            @Override
            public byte[] compress(byte[] data) throws IOException {
                threads.add(Thread.currentThread().threadId());
                bothStarted.countDown();
                try {
                    if (!bothStarted.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("Chunks did not execute concurrently");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
                return data;
            }

            @Override
            public byte[] decompress(byte[] data) { return data; }
        };
        var chunks = List.of(new byte[] {1}, new byte[] {2});
        var result = ChunkProcessor.compress(chunks, codec, 2);
        assertEquals(2, threads.size());
        assertArrayEquals(chunks.get(0), result.get(0));
        assertArrayEquals(chunks.get(1), result.get(1));
    }

    @Test
    void parallelFailuresPropagateAsIoExceptions() {
        var codec = Algorithms.create("deflate");
        assertThrows(IOException.class, () -> ChunkProcessor.decompress(
                List.of(new byte[] {0}, new byte[] {1}), codec, 2, List.of(1, 1)));
    }

    @Test
    void validatesWorkersAndSupportsNoChunks() throws IOException {
        var codec = Algorithms.create("none");
        assertThrows(IllegalArgumentException.class,
                () -> ChunkProcessor.compress(List.of(), codec, 0));
        assertTrue(ChunkProcessor.compress(List.of(), codec, 4).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> Algorithms.create("ans"),
                "Zstd must not be silently presented as a pure ANS compressor");
    }

    @Test
    void enforcesEachIndividualChunkBound() throws IOException {
        var codec = Algorithms.create("deflate");
        var encoded = ChunkProcessor.compress(List.of(new byte[64], new byte[8]), codec, 2);
        var decoded = ChunkProcessor.decompress(encoded, codec, 2, List.of(64, 8));
        assertEquals(8, decoded.get(1).length);
        assertThrows(IOException.class,
                () -> ChunkProcessor.decompress(encoded, codec, 2, List.of(64, 7)));
        assertThrows(IllegalArgumentException.class,
                () -> ChunkProcessor.decompress(encoded, codec, 2, List.of(64)));
    }
}
