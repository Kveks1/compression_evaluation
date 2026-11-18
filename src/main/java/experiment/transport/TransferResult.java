package experiment.transport;

/**
 * Measurements from one verified transfer. Transfer time is measured at the sender
 * from the first protocol byte through the receiver's payload acknowledgement;
 * it includes acknowledgement latency, but excludes connection establishment and
 * decompression. Wire bytes are forward application bytes, not TCP/IP bytes.
 */
public record TransferResult(long transferNanos, long decompressionNanos,
                             long wireBytes, long originalBytes, String sha256) {
}
