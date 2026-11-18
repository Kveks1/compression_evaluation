package compression;

import java.io.IOException;

/** Raw byte-copy baseline; does not add a compression container. */
public final class NoCompression implements CompressionAlgorithm {
    @Override
    public String name() { return "none"; }

    @Override
    public String configuration() { return "raw"; }

    @Override
    public byte[] compress(byte[] data) { return data.clone(); }

    @Override
    public byte[] decompress(byte[] data) { return data.clone(); }

    @Override
    public byte[] decompress(byte[] data, int maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("Maximum decoded bytes must be non-negative");
        }
        if (data.length > maxBytes) {
            throw new IOException("Decoded block exceeds " + maxBytes + " bytes");
        }
        return data.clone();
    }
}
