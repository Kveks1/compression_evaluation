package experiment.transport;

import compression.Algorithms;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Versioned framing shared by sender and receiver. All integer fields are big endian. */
final class Protocol {
    static final int MAGIC = 0x43585031; // CXP1
    static final int VERSION = 1;
    static final int ERROR = 0;
    static final int RECEIVED = 1;
    static final int VERIFIED = 2;
    static final int DIGEST_BYTES = 32;
    static final int MAX_CHUNKS = 16_384;
    static final int MAX_CHUNK_BYTES = 16 * 1024 * 1024;
    static final int MAX_ENCODED_CHUNK_BYTES = 17 * 1024 * 1024;
    static final long MAX_ORIGINAL_BYTES = 256L * 1024 * 1024;
    static final long MAX_ENCODED_BYTES = 512L * 1024 * 1024;
    static final int MAX_WORKERS = 64;

    private Protocol() { }

    static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }

    static byte[] algorithmBytes(String algorithm) throws IOException {
        require(algorithm != null && Algorithms.ids().contains(algorithm),
                "Unknown algorithm: " + algorithm);
        return algorithm.getBytes(StandardCharsets.US_ASCII);
    }

    static void writeAlgorithm(DataOutputStream output, String algorithm) throws IOException {
        byte[] bytes = algorithmBytes(algorithm);
        output.writeByte(bytes.length);
        output.write(bytes);
    }

    static String readAlgorithm(DataInputStream input) throws IOException {
        int length = input.readUnsignedByte();
        require(length >= 1 && length <= 32, "Invalid algorithm identifier length");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        String algorithm = new String(bytes, StandardCharsets.US_ASCII);
        algorithmBytes(algorithm);
        return algorithm;
    }

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JVM does not provide SHA-256", impossible);
        }
    }

    static void expectStatus(DataInputStream input, int expected) throws IOException {
        int status = input.readUnsignedByte();
        if (status == ERROR) throw new IOException("Receiver rejected transfer: " + input.readUTF());
        require(status == expected, "Unexpected receiver status: " + status);
    }

    static void sendError(DataOutputStream output, Exception error) throws IOException {
        String message = error.getMessage();
        if (message == null) message = error.getClass().getSimpleName();
        output.writeByte(ERROR);
        output.writeUTF(message.substring(0, Math.min(message.length(), 1000)));
        output.flush();
    }
}
