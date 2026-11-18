package experiment.transport;

import java.io.IOException;
import java.net.Socket;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Closes a socket at a total deadline, including otherwise unbounded blocking writes. */
final class SocketDeadline implements AutoCloseable {
    private static final ScheduledThreadPoolExecutor TIMER;

    static {
        TIMER = new ScheduledThreadPoolExecutor(1, task -> {
            Thread thread = new Thread(task, "transfer-deadlines");
            thread.setDaemon(true);
            return thread;
        });
        TIMER.setRemoveOnCancelPolicy(true);
    }

    private final ScheduledFuture<?> timer;

    SocketDeadline(Socket socket, int timeoutMillis) {
        timer = TIMER.schedule(() -> {
            try {
                socket.close();
            } catch (IOException ignored) {
                // The ordinary transfer operation reports the socket failure.
            }
        }, timeoutMillis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        timer.cancel(false);
    }
}
