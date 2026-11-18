package compression;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class CompressionAlgorithmTest {
    static Stream<CompressionAlgorithm> algorithms() {
        return Stream.of(new DeflateCompressor(), new Lz4Compressor(), new Lzma2Compressor(),
                new BrotliCompressor(), new ZstdCompressor());
    }

    @ParameterizedTest(name = "{0}: independent blocks round-trip")
    @MethodSource("algorithms")
    void roundTripsEmptyTinyRepeatedAndRandomBlocks(CompressionAlgorithm algorithm) throws IOException {
        byte[] random = new byte[16_387];
        new Random(42).nextBytes(random);
        byte[] repeated = "The quick brown fox jumps over the lazy dog.\n".repeat(400)
                .getBytes(StandardCharsets.UTF_8);
        for (byte[] input : new byte[][] {new byte[0], new byte[] {7}, repeated, random}) {
            byte[] original = input.clone();
            byte[] encoded = algorithm.compress(input);
            assertTrue(encoded.length > 0, algorithm.name() + " must emit a complete stream");
            assertArrayEquals(original, input, "Compression must not mutate its input");
            assertArrayEquals(input, algorithm.decompress(encoded), algorithm.name());
            // A different instance must decode the stream without hidden encoder state.
            CompressionAlgorithm decoder = algorithms().filter(a -> a.name().equals(algorithm.name()))
                    .findFirst().orElseThrow();
            assertArrayEquals(input, decoder.decompress(encoded), algorithm.name());
        }
    }

    @ParameterizedTest
    @MethodSource("algorithms")
    void truncatedStreamsAreRejected(CompressionAlgorithm algorithm) throws IOException {
        byte[] input = new byte[8193];
        new Random(123).nextBytes(input);
        byte[] encoded = algorithm.compress(input);
        byte[] truncated = Arrays.copyOf(encoded, encoded.length - 1);
        assertThrows(IOException.class, () -> algorithm.decompress(truncated), algorithm.name());
    }

    @ParameterizedTest
    @MethodSource("algorithms")
    void invalidStreamsAreRejected(CompressionAlgorithm algorithm) {
        byte[] invalid = {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff};
        assertThrows(IOException.class, () -> algorithm.decompress(invalid), algorithm.name());
    }

    @ParameterizedTest
    @MethodSource("algorithms")
    void boundedDecodeAllowsExactSizeAndRejectsOverflow(CompressionAlgorithm algorithm) throws IOException {
        byte[] input = new byte[8193];
        Arrays.fill(input, (byte) 5);
        byte[] encoded = algorithm.compress(input);
        assertArrayEquals(input, algorithm.decompress(encoded, input.length));
        assertThrows(IOException.class, () -> algorithm.decompress(encoded, input.length - 1));
        assertThrows(IOException.class, () -> algorithm.decompress(encoded, 0));
        assertArrayEquals(new byte[0], algorithm.decompress(algorithm.compress(new byte[0]), 0));
    }

    @Test
    void lz4FinishesMultipleInternalBlocks() throws IOException {
        byte[] input = new byte[4 * 1024 * 1024 + 17];
        new Random(7).nextBytes(input);
        CompressionAlgorithm algorithm = new Lz4Compressor();
        assertArrayEquals(input, algorithm.decompress(algorithm.compress(input)));
    }

    @Test
    void explicitCompressionSettingsRoundTrip() throws IOException {
        byte[] input = "configurable compression settings".repeat(10).getBytes(StandardCharsets.UTF_8);
        for (CompressionAlgorithm algorithm : new CompressionAlgorithm[] {
                new DeflateCompressor(0), new DeflateCompressor(9), new BrotliCompressor(0),
                new Lzma2Compressor(0), new ZstdCompressor(1)}) {
            assertArrayEquals(input, algorithm.decompress(algorithm.compress(input)));
            assertNotEquals("default", algorithm.configuration());
        }
    }

    @Test
    void invalidSettingsFailBeforeBenchmarking() {
        assertThrows(IllegalArgumentException.class, () -> new DeflateCompressor(-1));
        assertThrows(IllegalArgumentException.class, () -> new DeflateCompressor(10));
        assertThrows(IllegalArgumentException.class, () -> new BrotliCompressor(12));
        assertThrows(IllegalArgumentException.class, () -> new Lzma2Compressor(10));
        assertThrows(IllegalArgumentException.class, () -> new ZstdCompressor(23));
    }
}
