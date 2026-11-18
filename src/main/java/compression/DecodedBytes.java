package compression;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

final class DecodedBytes {
    private DecodedBytes() {}

    static byte[] read(InputStream input, int maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("Maximum decoded bytes must be non-negative");
        }
        var output = new ByteArrayOutputStream(Math.min(maxBytes, CompressionAlgorithm.BUFFER_SIZE));
        var buffer = new byte[CompressionAlgorithm.BUFFER_SIZE];
        int count;
        while ((count = input.read(buffer, 0,
                (int) Math.min(buffer.length, (long) maxBytes - output.size() + 1))) != -1) {
            if ((long) output.size() + count > maxBytes) {
                throw new IOException("Decoded block exceeds " + maxBytes + " bytes");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }
}
