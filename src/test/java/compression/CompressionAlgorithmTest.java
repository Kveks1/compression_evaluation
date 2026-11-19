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
    static Stream<Codec> algorithms() {
        return Codec.ids().stream().filter(id -> !id.equals("none")).map(Codec::fromId);
    }

    @ParameterizedTest(name = "{0}: independent blocks round-trip")
    @MethodSource("algorithms")
    void roundTripsEmptyTinyRepeatedAndRandomBlocks(Codec algorithm) throws IOException {
        byte[] random = new byte[16_387];
        new Random(42).nextBytes(random);
        byte[] repeated = "The quick brown fox jumps over the lazy dog.\n".repeat(400)
                .getBytes(StandardCharsets.UTF_8);
        for (byte[] input : new byte[][] {new byte[0], new byte[] {7}, repeated, random}) {
            byte[] original = input.clone();
            byte[] encoded = algorithm.compress(input);
            assertTrue(encoded.length > 0, algorithm.name() + " must emit a complete stream");
            assertArrayEquals(original, input, "Compression must not mutate its input");
            assertArrayEquals(input, algorithm.decompress(encoded, input.length), algorithm.name());

        }
    }

    @ParameterizedTest
    @MethodSource("algorithms")
    void truncatedStreamsAreRejected(Codec algorithm) throws IOException {
        byte[] input = new byte[8193];
        new Random(123).nextBytes(input);
        byte[] encoded = algorithm.compress(input);
        byte[] truncated = Arrays.copyOf(encoded, encoded.length - 1);
        assertThrows(IOException.class, () -> algorithm.decompress(truncated, input.length), algorithm.name());
    }

    @ParameterizedTest
    @MethodSource("algorithms")
    void invalidStreamsAreRejected(Codec algorithm) {
        byte[] invalid = {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff};
        assertThrows(IOException.class, () -> algorithm.decompress(invalid, 8193), algorithm.name());
    }

    @ParameterizedTest
    @MethodSource("algorithms")
    void boundedDecodeAllowsExactSizeAndRejectsOverflow(Codec algorithm) throws IOException {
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
        Codec algorithm = Codec.LZ4;
        assertArrayEquals(input, algorithm.decompress(algorithm.compress(input), input.length));
    }

    @Test
    void recordsStudyConfigurationsInReproducibleOrder() {
        assertEquals(java.util.List.of("none", "deflate", "lz4", "zstd", "brotli", "lzma2"), Codec.ids());
        assertEquals(java.util.List.of("raw", "level=6;format=zlib", "mode=fast;format=lz4-frame;blockBytes=4194304",
                "level=3;format=zstd-frame", "quality=11;windowBits=22;mode=generic",
                "preset=6;dictionaryBytes=8388608;format=raw-lzma2"),
                Codec.ids().stream().map(Codec::fromId).map(Codec::configuration).toList());
    }
}
