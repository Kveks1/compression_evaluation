package compression;

import com.aayushatharva.brotli4j.Brotli4jLoader;
import com.aayushatharva.brotli4j.decoder.BrotliInputStream;
import com.aayushatharva.brotli4j.encoder.Encoder;

import java.io.IOException;
import java.io.ByteArrayInputStream;

public class BrotliCompressor implements CompressionAlgorithm {
    private final int quality;

    static {
        Brotli4jLoader.ensureAvailability();
    }

    public BrotliCompressor() {
        this(11);
    }

    public BrotliCompressor(int quality) {
        if (quality < 0 || quality > 11) {
            throw new IllegalArgumentException("Brotli quality must be between 0 and 11");
        }
        this.quality = quality;
    }

    @Override
    public String configuration() {
        return "quality=" + quality + ";windowBits=22;mode=generic";
    }

    @Override
    public byte[] compress(byte[] data) throws IOException {
        return Encoder.compress(data, Encoder.Parameters.create(quality, 22, Encoder.Mode.GENERIC));
    }

    @Override
    public byte[] decompress(byte[] data) throws IOException {
        return decompress(data, Integer.MAX_VALUE);
    }

    @Override
    public byte[] decompress(byte[] data, int maxBytes) throws IOException {
        try (var decoder = new BrotliInputStream(new ByteArrayInputStream(data), BUFFER_SIZE, BUFFER_SIZE)) {
            return DecodedBytes.read(decoder, maxBytes);
        }
    }
}
