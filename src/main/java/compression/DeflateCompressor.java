package compression;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.Deflater;
import java.util.zip.InflaterInputStream;

public class DeflateCompressor implements CompressionAlgorithm {
    private final int level;

    public DeflateCompressor() {
        this(6);
    }

    public DeflateCompressor(int level) {
        if (level < 0 || level > 9) {
            throw new IllegalArgumentException("Deflate level must be between 0 and 9");
        }
        this.level = level;
    }

    @Override
    public String configuration() {
        return "level=" + level + ";format=zlib";
    }

    @Override
    public byte[] compress(byte[] data) throws IOException {
        var compressedOutput = new ByteArrayOutputStream();
        var deflater = new Deflater(level);
        try {

            deflater.setInput(data);
            deflater.finish();
            var buffer = new byte[BUFFER_SIZE];

            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                compressedOutput.write(buffer, 0, count);
            }
            return compressedOutput.toByteArray();
        } finally {
            deflater.end();
        }
    }

    @Override
    public byte[] decompress(byte[] data) throws IOException {
        return decompress(data, Integer.MAX_VALUE);
    }

    @Override
    public byte[] decompress(byte[] data, int maxBytes) throws IOException {
        try (var inflater = new InflaterInputStream(new ByteArrayInputStream(data))) {
            return DecodedBytes.read(inflater, maxBytes);
        }
    }
}
