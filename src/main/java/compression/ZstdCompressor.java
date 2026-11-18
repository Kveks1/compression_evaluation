package compression;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

public class ZstdCompressor implements CompressionAlgorithm {
    private final int level;

    public ZstdCompressor() {
        this(3);
    }

    public ZstdCompressor(int level) {
        if (level < 1 || level > 22) {
            throw new IllegalArgumentException("Zstd level must be between 1 and 22");
        }
        this.level = level;
    }

    @Override
    public String configuration() {
        return "level=" + level + ";format=zstd-frame";
    }

    @Override
    public byte[] compress(byte[] data) throws IOException {
        var compressedOutput = new ByteArrayOutputStream();
        try (var zos = new ZstdOutputStream(compressedOutput, level)) {
            zos.write(data);
        }
        // close() completes the frame before bytes are copied out.
        return compressedOutput.toByteArray();
    }

    @Override
    public byte[] decompress(byte[] data) throws IOException {
        return decompress(data, Integer.MAX_VALUE);
    }

    @Override
    public byte[] decompress(byte[] data, int maxBytes) throws IOException {
        try (var zis = new ZstdInputStream(new ByteArrayInputStream(data))) {
            return DecodedBytes.read(zis, maxBytes);
        }
    }
}
