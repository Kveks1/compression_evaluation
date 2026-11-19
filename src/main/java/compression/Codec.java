package compression;

import com.aayushatharva.brotli4j.Brotli4jLoader;
import com.aayushatharva.brotli4j.decoder.BrotliInputStream;
import com.aayushatharva.brotli4j.encoder.Encoder;
import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import net.jpountz.lz4.LZ4FrameInputStream;
import net.jpountz.lz4.LZ4FrameOutputStream;
import org.tukaani.xz.FinishableWrapperOutputStream;
import org.tukaani.xz.LZMA2InputStream;
import org.tukaani.xz.LZMA2Options;

import java.io.*;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.Deflater;
import java.util.zip.InflaterInputStream;

/** Study configurations in trial order before shuffling. Each chunk is a complete stream. */
public enum Codec implements CompressionAlgorithm {
    NONE("raw"),
    DEFLATE("level=6;format=zlib"),
    LZ4("mode=fast;format=lz4-frame;blockBytes=4194304"),
    ZSTD("level=3;format=zstd-frame"),
    BROTLI("quality=11;windowBits=22;mode=generic"),
    LZMA2("preset=6;dictionaryBytes=8388608;format=raw-lzma2");

    private static final int DICTIONARY_SIZE = 8 * 1024 * 1024;
    private static final List<String> IDS = Arrays.stream(values())
            .map(codec -> codec.name().toLowerCase(Locale.ROOT)).toList();
    private final String configuration;

    Codec(String configuration) {
        this.configuration = configuration;
    }

    public String configuration() {
        return configuration;
    }

    public static List<String> ids() {
        return IDS;
    }

    public static Codec fromId(String id) {
        Codec codec = valueOf(id.toUpperCase(Locale.ROOT));
        if (codec == BROTLI) Brotli4jLoader.ensureAvailability();
        return codec;
    }

    @Override
    public byte[] compress(byte[] data) throws IOException {
        return switch (this) {
            case NONE -> data.clone();
            case DEFLATE -> deflate(data);
            case BROTLI -> Encoder.compress(data, Encoder.Parameters.create(11, 22, Encoder.Mode.GENERIC));
            case LZ4, ZSTD, LZMA2 -> {
                var bytes = new ByteArrayOutputStream();
                try (var stream = encodingStream(bytes)) {
                    stream.write(data);
                }
                yield bytes.toByteArray(); // Closing the stream finishes the frame.
            }
        };
    }

    private OutputStream encodingStream(ByteArrayOutputStream bytes) throws IOException {
        return switch (this) {
            case LZ4 -> new LZ4FrameOutputStream(bytes);
            case ZSTD -> new ZstdOutputStream(bytes, 3);
            case LZMA2 -> {
                var options = new LZMA2Options(6);
                options.setDictSize(DICTIONARY_SIZE);
                yield options.getOutputStream(new FinishableWrapperOutputStream(bytes));
            }
            default -> throw new IllegalStateException("No stream encoder for " + this);
        };
    }

    private static byte[] deflate(byte[] data) {
        var bytes = new ByteArrayOutputStream();
        var deflater = new Deflater(6);
        try {
            deflater.setInput(data);
            deflater.finish();
            var buffer = new byte[BUFFER_SIZE];
            while (!deflater.finished()) {
                int count = deflater.deflate(buffer);
                bytes.write(buffer, 0, count);
            }
            return bytes.toByteArray();
        } finally {
            deflater.end();
        }
    }

    @Override
    public byte[] decompress(byte[] data, int maxBytes) throws IOException {
        var bytes = new ByteArrayInputStream(data);
        try (InputStream decoded = switch (this) {
            case NONE -> bytes;
            case DEFLATE -> new InflaterInputStream(bytes);
            case LZ4 -> new LZ4FrameInputStream(bytes);
            case ZSTD -> new ZstdInputStream(bytes);
            case BROTLI -> new BrotliInputStream(bytes, BUFFER_SIZE, BUFFER_SIZE);
            case LZMA2 -> new LZMA2InputStream(bytes, DICTIONARY_SIZE);
        }) {
            return DecodedBytes.read(decoded, maxBytes);
        }
    }
}
