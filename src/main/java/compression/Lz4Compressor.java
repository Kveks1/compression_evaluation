package compression;

import net.jpountz.lz4.LZ4FrameInputStream;
import net.jpountz.lz4.LZ4FrameOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

public class Lz4Compressor implements CompressionAlgorithm {
    @Override
    public String configuration() {
        return "mode=fast;format=lz4-frame;blockBytes=4194304";
    }

    @Override
    public byte[] compress(byte[] data) throws IOException {
        var compressedOutput = new ByteArrayOutputStream();
        try (var lz4Out = new LZ4FrameOutputStream(compressedOutput)) {
            lz4Out.write(data);
        }
        // close() emits buffered blocks and the mandatory frame end marker.
        return compressedOutput.toByteArray();
    }

    @Override
    public byte[] decompress(byte[] data) throws IOException {
        return decompress(data, Integer.MAX_VALUE);
    }

    @Override
    public byte[] decompress(byte[] data, int maxBytes) throws IOException {
        try (var lz4In = new LZ4FrameInputStream(new ByteArrayInputStream(data))) {
            return DecodedBytes.read(lz4In, maxBytes);
        }
    }
}
