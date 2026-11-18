package experiment.transport;

import compression.Algorithms;
import compression.ChunkProcessor;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/**
 * A sequential experiment receiver: each connection carries exactly one trial.
 * Codec work within a trial can use multiple workers. There is no concurrent-trial
 * interference. Intended for a controlled experiment network, not public hosting.
 */
public final class TcpReceiver implements AutoCloseable {
    private final ServerSocket listener;
    private final int timeoutMillis;
    private volatile Socket activeSocket;
    private volatile boolean closed;

    public TcpReceiver(String bind, int port, int timeoutMillis) throws IOException {
        if (bind == null || bind.isBlank()) throw new IllegalArgumentException("Bind address is required");
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Invalid port");
        if (timeoutMillis <= 0) throw new IllegalArgumentException("Timeout must be positive");
        this.timeoutMillis = timeoutMillis;
        listener = new ServerSocket();
        try {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(InetAddress.getByName(bind), port));
        } catch (IOException | RuntimeException failure) {
            listener.close();
            throw failure;
        }
    }

    public int port() {
        return listener.getLocalPort();
    }

    /** Blocks until close is called; malformed or timed-out clients do not stop the listener. */
    public void serve() throws IOException {
        while (!closed) {
            Socket socket;
            try {
                socket = listener.accept();
            } catch (SocketException error) {
                if (closed) return;
                throw error;
            }
            activeSocket = socket;
            try (socket; var deadline = new SocketDeadline(socket, timeoutMillis)) {
                if (closed) return;
                socket.setSoTimeout(timeoutMillis);
                socket.setTcpNoDelay(true);
                handle(socket);
            } catch (IOException error) {
                // The peer may disappear before an error response can be delivered.
                // Its failed trial must not prevent subsequent measurements.
            } finally {
                activeSocket = null;
            }
        }
    }

    private void handle(Socket socket) throws IOException {
        var input = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        var output = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        try {
            Protocol.require(input.readInt() == Protocol.MAGIC, "Invalid protocol magic");
            Protocol.require(input.readUnsignedShort() == Protocol.VERSION, "Unsupported protocol version");
            String algorithm = Protocol.readAlgorithm(input);
            int workers = input.readInt();
            Protocol.require(workers >= 1 && workers <= Protocol.MAX_WORKERS, "Invalid worker count");
            int count = input.readInt();
            Protocol.require(count >= 1 && count <= Protocol.MAX_CHUNKS, "Invalid chunk count");
            long declaredOriginalBytes = input.readLong();
            Protocol.require(declaredOriginalBytes >= 0 && declaredOriginalBytes <= Protocol.MAX_ORIGINAL_BYTES,
                    "Invalid total original size");
            byte[] expectedDigest = new byte[Protocol.DIGEST_BYTES];
            input.readFully(expectedDigest);
            List<byte[]> encodedChunks = new ArrayList<>(count);
            List<Integer> originalSizes = new ArrayList<>(count);
            long originalBytes = 0;
            long encodedBytes = 0;
            for (int index = 0; index < count; index++) {
                int originalSize = input.readInt();
                int encodedSize = input.readInt();
                Protocol.require(originalSize >= 0 && originalSize <= Protocol.MAX_CHUNK_BYTES,
                        "Invalid original chunk size");
                Protocol.require(encodedSize >= 0 && encodedSize <= Protocol.MAX_ENCODED_CHUNK_BYTES,
                        "Invalid encoded chunk size");
                originalBytes += originalSize;
                encodedBytes += encodedSize;
                Protocol.require(originalBytes <= declaredOriginalBytes, "Original sizes exceed declared total");
                Protocol.require(encodedBytes <= Protocol.MAX_ENCODED_BYTES, "Encoded data exceeds transfer limit");
                byte[] encoded = new byte[encodedSize];
                input.readFully(encoded);
                encodedChunks.add(encoded);
                originalSizes.add(originalSize);
            }
            Protocol.require(originalBytes == declaredOriginalBytes, "Original sizes do not match declared total");
            output.writeByte(Protocol.RECEIVED);
            output.flush();

            var codec = Algorithms.create(algorithm);
            long start = System.nanoTime();
            boolean rawTransfer = algorithm.equals("none");
            List<byte[]> decodedChunks = rawTransfer ? encodedChunks
                    : ChunkProcessor.decompress(encodedChunks, codec, workers, originalSizes);
            long decompressionNanos = rawTransfer ? 0 : System.nanoTime() - start;
            MessageDigest digest = Protocol.digest();
            for (int index = 0; index < count; index++) {
                byte[] decoded = decodedChunks.get(index);
                Protocol.require(decoded.length == originalSizes.get(index), "Decompressed chunk length mismatch");
                digest.update(decoded);
            }
            byte[] actualDigest = digest.digest();
            Protocol.require(MessageDigest.isEqual(expectedDigest, actualDigest), "Decompressed SHA-256 mismatch");
            output.writeByte(Protocol.VERIFIED);
            output.writeLong(decompressionNanos);
            output.writeLong(originalBytes);
            output.write(actualDigest);
            output.flush();
        } catch (IOException | RuntimeException error) {
            Protocol.sendError(output, error);
        }
    }

    /** Closes both the listener and a current transfer, unblocking serve(). */
    @Override
    public void close() throws IOException {
        closed = true;
        IOException failure = null;
        try {
            listener.close();
        } catch (IOException error) {
            failure = error;
        }
        Socket current = activeSocket;
        if (current != null) {
            try {
                current.close();
            } catch (IOException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }
}
