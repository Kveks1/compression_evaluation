package compression;

import java.io.IOException;

/** Independent chunk operations. Decoders must enforce the output limit while reading. */
public interface CompressionAlgorithm {
    int BUFFER_SIZE = 8192;

    byte[] compress(byte[] data) throws IOException;
    byte[] decompress(byte[] data, int maxBytes) throws IOException;
}
