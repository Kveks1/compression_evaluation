package compression;

import java.util.List;
import java.util.Locale;

public final class Algorithms {
    private Algorithms() {}

    public static List<String> ids() {
        return List.of("none", "deflate", "lz4", "zstd", "brotli", "lzma2");
    }

    public static CompressionAlgorithm create(String id) {
        return switch (id.toLowerCase(Locale.ROOT)) {
            case "none" -> new NoCompression();
            case "deflate" -> new DeflateCompressor();
            case "lz4" -> new Lz4Compressor();
            case "zstd" -> new ZstdCompressor();
            case "brotli" -> new BrotliCompressor();
            case "lzma2" -> new Lzma2Compressor();
            default -> throw new IllegalArgumentException("Unknown algorithm '" + id + "'; choose " + ids());
        };
    }
}
