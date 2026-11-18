package experiment.transport;

import compression.Algorithms;
import compression.ChunkProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class TcpTransferTest {
    private TcpReceiver receiver;
    private CompletableFuture<Void> serving;

    @BeforeEach
    void startReceiver() throws IOException {
        receiver = new TcpReceiver("127.0.0.1", 0, 10_000);
        serving = CompletableFuture.runAsync(() -> {
            try {
                receiver.serve();
            } catch (IOException error) {
                throw new RuntimeException(error);
            }
        });
    }

    @AfterEach
    void stopReceiver() throws IOException {
        receiver.close();
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> serving.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "deflate", "lz4", "zstd", "brotli", "lzma2"})
    void transfersOrderedChunksAndReportsVerifiedMetrics(String algorithm) throws Exception {
        byte[] raw = "TCP compression experiment.\n".repeat(900).getBytes(StandardCharsets.UTF_8);
        List<byte[]> chunks = List.of(Arrays.copyOfRange(raw, 0, 4000),
                Arrays.copyOfRange(raw, 4000, 16000), Arrays.copyOfRange(raw, 16000, raw.length));
        var codec = Algorithms.create(algorithm);
        List<byte[]> encoded = ChunkProcessor.compress(chunks, codec, 3);
        byte[] digest = Protocol.digest().digest(raw);
        TransferResult result = TransferClient.send("127.0.0.1", receiver.port(), 10_000,
                algorithm, 3, encoded, chunks.stream().map(c -> c.length).toList(), digest);

        assertEquals(raw.length, result.originalBytes());
        assertEquals(HexFormat.of().formatHex(digest), result.sha256());
        assertTrue(result.transferNanos() > 0);
        if (algorithm.equals("none")) assertEquals(0, result.decompressionNanos());
        else assertTrue(result.decompressionNanos() > 0);
        long expectedBytes = 55L + algorithm.length() + 8L * chunks.size()
                + encoded.stream().mapToLong(c -> c.length).sum();
        assertEquals(expectedBytes, result.wireBytes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"none", "deflate", "lz4", "zstd", "brotli", "lzma2"})
    void acceptsEmptyFile(String algorithm) throws Exception {
        byte[] empty = new byte[0];
        TransferResult result = TransferClient.send("127.0.0.1", receiver.port(), 10_000,
                algorithm, 1, List.of(Algorithms.create(algorithm).compress(empty)),
                List.of(0), Protocol.digest().digest(empty));
        assertEquals(0, result.originalBytes());
    }

    @Test
    void integrityFailureIsReportedAndReceiverContinuesServing() throws Exception {
        byte[] raw = "verified bytes".getBytes(StandardCharsets.US_ASCII);
        IOException failure = assertThrows(IOException.class, () -> TransferClient.send(
                "127.0.0.1", receiver.port(), 10_000, "none", 1,
                List.of(raw), List.of(raw.length), new byte[32]));
        assertTrue(failure.getMessage().contains("SHA-256"));
        assertEquals(raw.length, TransferClient.send("127.0.0.1", receiver.port(), 10_000,
                "none", 1, List.of(raw), List.of(raw.length), Protocol.digest().digest(raw)).originalBytes());
    }

    @Test
    void corruptedCompressedDataDoesNotBecomeASuccessfulTrial() throws Exception {
        assertThrows(IOException.class, () -> TransferClient.send("127.0.0.1", receiver.port(),
                10_000, "deflate", 1, List.of(new byte[]{1, 2, 3}), List.of(10), new byte[32]));
    }

    @Test
    void decodedDataCannotExceedDeclaredLength() throws Exception {
        byte[] raw = new byte[50_000];
        byte[] encoded = Algorithms.create("deflate").compress(raw);
        assertThrows(IOException.class, () -> TransferClient.send("127.0.0.1", receiver.port(),
                10_000, "deflate", 1, List.of(encoded), List.of(1), Protocol.digest().digest(raw)));
    }

    @Test
    void rejectsMalformedChunkLengthBeforeAllocation() throws Exception {
        try (Socket socket = new Socket("127.0.0.1", receiver.port())) {
            socket.setSoTimeout(2000);
            var output = new DataOutputStream(socket.getOutputStream());
            var input = new DataInputStream(socket.getInputStream());
            output.writeInt(Protocol.MAGIC);
            output.writeShort(Protocol.VERSION);
            Protocol.writeAlgorithm(output, "none");
            output.writeInt(1);
            output.writeInt(1);
            output.writeLong(1);
            output.write(new byte[32]);
            output.writeInt(1);
            output.writeInt(Integer.MAX_VALUE);
            output.flush();
            assertEquals(Protocol.ERROR, input.readUnsignedByte());
            assertTrue(input.readUTF().contains("encoded chunk size"));
        }
    }

    @Test
    void rejectsInvalidClientInputsWithoutConnecting() {
        assertThrows(IOException.class, () -> TransferClient.send("127.0.0.1", 1, 100,
                "none", 0, List.of(new byte[0]), List.of(0), new byte[32]));
        assertThrows(IOException.class, () -> TransferClient.send("127.0.0.1", 1, 100,
                "none", 1, List.of(new byte[0]), List.of(1, 2), new byte[32]));
        assertThrows(IOException.class, () -> TransferClient.send("127.0.0.1", 1, 100,
                "ans", 1, List.of(new byte[0]), List.of(0), new byte[32]));
    }

    @Test
    void boundsTimeWaitingForAnUnresponsiveReceiver() throws Exception {
        try (ServerSocket unresponsive = new ServerSocket(0)) {
            assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                    assertThrows(IOException.class, () -> TransferClient.send("127.0.0.1",
                            unresponsive.getLocalPort(), 200, "none", 1,
                            List.of(new byte[0]), List.of(0), Protocol.digest().digest(new byte[0]))));
        }
    }

    @Test
    void deadlineAlsoInterruptsWritesToAPeerThatNeverReads() throws Exception {
        try (ServerSocket unresponsive = new ServerSocket()) {
            unresponsive.setReceiveBufferSize(1024);
            unresponsive.bind(new InetSocketAddress("127.0.0.1", 0));
            byte[] largePayload = new byte[16 * 1024 * 1024];
            byte[] digest = Protocol.digest().digest(largePayload);
            assertTimeoutPreemptively(Duration.ofSeconds(3), () ->
                    assertThrows(IOException.class, () -> TransferClient.send("127.0.0.1",
                            unresponsive.getLocalPort(), 200, "none", 1,
                            List.of(largePayload), List.of(largePayload.length), digest)));
        }
    }

    @Test
    void closingReceiverInterruptsAnIncompleteRequest() throws Exception {
        try (Socket socket = new Socket("127.0.0.1", receiver.port())) {
            socket.getOutputStream().write(1);
            receiver.close();
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> serving.get());
        }
    }
}
