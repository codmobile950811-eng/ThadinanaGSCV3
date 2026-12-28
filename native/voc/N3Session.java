package local.djiunchained.voc;

import local.djiunchained.voc.protocol.Duml;
import local.djiunchained.voc.protocol.LogicLinkDecoder;
import local.djiunchained.voc.protocol.LogicLinkPacket;
import local.djiunchained.voc.protocol.N3ControlPackets;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

final class N3Session implements Closeable {
    interface Listener {
        void onStatus(String message);
        void onVideo(byte[] bytes);
        void onStats(long videoBytes, long videoPackets, long discardedBytes);
        void onFailure(String message, Throwable error);
    }

    private final InputStream input;
    private final OutputStream output;
    private final Listener listener;
    private final LogicLinkDecoder decoder = new LogicLinkDecoder();
    private final ScheduledExecutorService workers = Executors.newScheduledThreadPool(2);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong videoBytes = new AtomicLong();
    private final AtomicLong videoPackets = new AtomicLong();
    private final Object writeLock = new Object();
    // ---- camera control (DUML over logiclink port 0x7530); one command in flight at a time ----
    private static final class Waiter { final CountDownLatch done = new CountDownLatch(1); volatile byte[] payload; }
    private final ConcurrentHashMap<Integer, Waiter> pending = new ConcurrentHashMap<>();
    private final AtomicInteger camSeq = new AtomicInteger(0x0100);
    private final Object camLock = new Object();

    N3Session(InputStream input, OutputStream output, Listener listener) {
        this.input = input;
        this.output = output;
        this.listener = listener;
    }

    void start() {
        listener.onStatus("USB accessory open; starting N3 logiclink session");
        workers.execute(this::readLoop);
        workers.scheduleWithFixedDelay(this::sendKeepaliveSafely, 0, 5, TimeUnit.SECONDS);
        workers.scheduleWithFixedDelay(
                () -> listener.onStats(videoBytes.get(), videoPackets.get(), decoder.discardedBytes()),
                1, 1, TimeUnit.SECONDS);
    }

    private void readLoop() {
        byte[] readBuffer = new byte[64 * 1024];
        try {
            while (!closed.get()) {
                int count = input.read(readBuffer);
                if (count < 0) {
                    throw new IOException("USB accessory reached end of stream");
                }
                if (count == 0) {
                    continue;
                }
                decoder.accept(readBuffer, 0, count, this::handlePacket);
            }
        } catch (IOException | RuntimeException error) {
            if (!closed.get()) {
                listener.onFailure("USB read failed", error);
                close();
            }
        }
    }

    private void handlePacket(LogicLinkPacket packet) {
        if (packet.port() == LogicLinkDecoder.VIDEO_PORT) {
            videoPackets.incrementAndGet();
            videoBytes.addAndGet(packet.payload().length);
            listener.onVideo(packet.payload());
            return;
        }
        if (pending.isEmpty()) {
            return;
        }
        Duml.Packet d = Duml.decode(packet.payload());
        if (d != null && (d.cmdType() & Duml.CMDTYPE_REPLY) != 0) {
            Waiter w = pending.get(d.seq());
            if (w != null) {
                w.payload = d.payload();
                w.done.countDown();
            }
        }
    }

    /**
     * Sends one camera command (cmdSet 0x02) to the air unit and waits for its reply.
     * Returns the reply payload (first byte = status, 0x00 = ok) or null on timeout / no link.
     */
    byte[] cameraCommand(int cmdId, byte[] payload, long timeoutMs) {
        if (closed.get()) {
            return null;
        }
        synchronized (camLock) {
            int seq = camSeq.getAndIncrement() & 0xFFFF;
            Waiter w = new Waiter();
            pending.put(seq, w);
            try {
                byte[] frame = Duml.logicLink(Duml.CONTROL_PORT, Duml.encode(Duml.ADDR_MOBILE, Duml.ADDR_CAMERA, seq,
                        Duml.CMDTYPE_REQUEST, Duml.CMDSET_CAMERA, cmdId, payload));
                synchronized (writeLock) {
                    output.write(frame);
                    output.flush();
                }
                return w.done.await(timeoutMs, TimeUnit.MILLISECONDS) ? w.payload : null;
            } catch (IOException e) {
                return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } finally {
                pending.remove(seq);
            }
        }
    }

    private void sendKeepaliveSafely() {
        if (closed.get()) {
            return;
        }
        try {
            synchronized (writeLock) {
                for (byte[] packet : N3ControlPackets.copies()) {
                    output.write(packet);
                }
                output.flush();
            }
        } catch (IOException error) {
            if (!closed.get()) {
                listener.onFailure("N3 video-start/keepalive write failed", error);
                close();
            }
        }
    }

    void requestKeepalive() {
        if (closed.get()) {
            return;
        }
        try {
            workers.execute(this::sendKeepaliveSafely);
        } catch (RejectedExecutionException ignored) {
            // The transport closed between the state check and task submission.
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        workers.shutdownNow();
        try {
            input.close();
        } catch (IOException ignored) {
        }
        try {
            output.close();
        } catch (IOException ignored) {
        }
    }
}
