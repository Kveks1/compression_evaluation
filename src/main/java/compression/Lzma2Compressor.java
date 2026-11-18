package compression;

import org.tukaani.xz.FinishableWrapperOutputStream;
import org.tukaani.xz.LZMA2InputStream;
import org.tukaani.xz.LZMA2Options;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

public class Lzma2Compressor implements CompressionAlgorithm {
    private static final int DICTIONARY_SIZE = 8 * 1024 * 1024;
    private final int preset;

    public Lzma2Compressor() {
        this(6);
    }

    public Lzma2Compressor(int preset) {
        if (preset < 0 || preset > 9) {
            throw new IllegalArgumentException("LZMA2 preset must be between 0 and 9");
        }
        this.preset = preset;
    }

    @Override
    public String configuration() {
        return "preset=" + preset + ";dictionaryBytes=" + DICTIONARY_SIZE + ";format=raw-lzma2";
    }

    @Override
    public byte[] compress(byte[] data) throws IOException {
        var options = new LZMA2Options(preset);
        options.setDictSize(DICTIONARY_SIZE);

        var output = new ByteArrayOutputStream();

        try (var encoder = options.getOutputStream(new FinishableWrapperOutputStream(output))) {
            encoder.write(data);
        }

        return output.toByteArray();
    }

    @Override
    public byte[] decompress(byte[] data) throws IOException {
        return decompress(data, Integer.MAX_VALUE);
    }

    @Override
    public byte[] decompress(byte[] data, int maxBytes) throws IOException {
        try (var decoder = new LZMA2InputStream(new ByteArrayInputStream(data), DICTIONARY_SIZE)) {
            return DecodedBytes.read(decoder, maxBytes);
        }
    }
}
