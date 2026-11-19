package experiment.transport;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/** Sends one already-compressed, ordered sequence of chunks over a fresh TCP connection. */
public final class TransferClient {
    private TransferClient() { }

    public static TransferResult send(String host, int port, int timeoutMillis,
                                      String algorithm, int workers,
                                      List<byte[]> compressedChunks, List<Integer> originalSizes,
                                      byte[] expectedSha256) throws IOException {
        Protocol.require(host != null && !host.isBlank(), "Host must be specified");
        Protocol.require(port >= 1 && port <= 65535, "Port must be between 1 and 65535");
        Protocol.require(timeoutMillis > 0, "Timeout must be positive");
        Protocol.require(workers >= 1 && workers <= Protocol.MAX_WORKERS,
                "Workers must be between 1 and " + Protocol.MAX_WORKERS);
        byte[] algorithmBytes = Protocol.algorithmBytes(algorithm);
        Protocol.require(compressedChunks != null && originalSizes != null,
                "Chunk lists are required");
        Protocol.require(!compressedChunks.isEmpty() && compressedChunks.size() <= Protocol.MAX_CHUNKS,
                "Chunk count must be between 1 and " + Protocol.MAX_CHUNKS);
        Protocol.require(compressedChunks.size() == originalSizes.size(), "Chunk size list mismatch");
        Protocol.require(expectedSha256 != null && expectedSha256.length == Protocol.DIGEST_BYTES,
                "Expected SHA-256 must contain 32 bytes");
        long originalBytes = 0;
        long payloadBytes = 0;
        for (int index = 0; index < compressedChunks.size(); index++) {
            Integer originalSize = originalSizes.get(index);
            byte[] encoded = compressedChunks.get(index);
            Protocol.require(originalSize != null && originalSize >= 0
                            && originalSize <= Protocol.MAX_CHUNK_BYTES, "Invalid original chunk size");
            Protocol.require(encoded != null && encoded.length <= Protocol.MAX_ENCODED_CHUNK_BYTES,
                    "Invalid compressed chunk size");
            originalBytes += originalSize;
            payloadBytes += encoded.length;
        }
        Protocol.require(originalBytes <= Protocol.MAX_ORIGINAL_BYTES,
                "Original data exceeds the 256 MiB transfer limit");
        Protocol.require(payloadBytes <= Protocol.MAX_ENCODED_BYTES,
                "Encoded data exceeds the 512 MiB transfer limit");
        long wireBytes = 55L + algorithmBytes.length + 8L * compressedChunks.size() + payloadBytes;

        try (Socket socket = new Socket(); var deadline = new SocketDeadline(socket, timeoutMillis)) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            socket.setTcpNoDelay(true);
            try (var output = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                 var input = new DataInputStream(new BufferedInputStream(socket.getInputStream()))) {
                long start = System.nanoTime();
                output.writeInt(Protocol.MAGIC);
                output.writeShort(Protocol.VERSION);
                Protocol.writeAlgorithm(output, algorithm);
                output.writeInt(workers);
                output.writeInt(compressedChunks.size());
                output.writeLong(originalBytes);
                output.write(expectedSha256);
                for (int index = 0; index < compressedChunks.size(); index++) {
                    byte[] encoded = compressedChunks.get(index);
                    output.writeInt(originalSizes.get(index));
                    output.writeInt(encoded.length);
                    output.write(encoded);
                }
                output.flush();
                // A local flush can finish while TCP still has queued data. Waiting for RECEIVED
                // includes the return trip of a short acknowledgement but uses one clock.
                Protocol.expectStatus(input, Protocol.RECEIVED);
                long transferNanos = System.nanoTime() - start;
                Protocol.expectStatus(input, Protocol.VERIFIED);
                long decompressionNanos = input.readLong();
                long receivedOriginalBytes = input.readLong();
                byte[] actualDigest = new byte[Protocol.DIGEST_BYTES];
                input.readFully(actualDigest);
                Protocol.require(decompressionNanos >= 0, "Invalid receiver decompression time");
                Protocol.require(originalBytes == receivedOriginalBytes, "Receiver length mismatch");
                Protocol.require(MessageDigest.isEqual(expectedSha256, actualDigest),
                        "Receiver SHA-256 mismatch");
                return new TransferResult(transferNanos, decompressionNanos, wireBytes,
                        originalBytes, HexFormat.of().formatHex(actualDigest));
            }
        }
    }
}
