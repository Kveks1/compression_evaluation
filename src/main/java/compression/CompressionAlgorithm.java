package compression;

import java.io.IOException;

/** An independent, complete compressed stream is produced for every input block. */
public interface CompressionAlgorithm {
    int BUFFER_SIZE = 8192;

    default String name() {
        return getClass().getSimpleName().replace("Compressor", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** Settings recorded with benchmark results so runs can be reproduced. */
    default String configuration() {
        return "default";
    }

    byte[] compress(byte[] data) throws IOException;

    byte[] decompress(byte[] data) throws IOException;

    /** Built-in codecs enforce this bound while decoding, before growing the output array. */
    default byte[] decompress(byte[] data, int maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("Maximum decoded bytes must be non-negative");
        }
        byte[] decoded = decompress(data);
        if (decoded.length > maxBytes) {
            throw new IOException("Decoded block exceeds " + maxBytes + " bytes");
        }
        return decoded;
    }
}
