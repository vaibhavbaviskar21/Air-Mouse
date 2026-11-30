package org.jadoo.airmouse;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.security.GeneralSecurityException;
import java.util.Arrays;

final class Transport implements Runnable {
    interface Listener {
        void status(boolean connected, String message);
        void ended();
        default void receiverState(boolean paused, boolean keyboard) { }
        default void commandRejected() { }
    }

    private static final long KEEPALIVE_NS = 50_000_000;
    private static final long PING_NS = 1_000_000_000;
    private static final long OFFLINE_NS = 3 * PING_NS;
    private static final long SEND_RETRY_NS = 1_000_000;

    private final Wire wire;
    private final Listener listener;
    private final int[] totals = new int[4];
    private final double[] remainder = new double[4];
    private final KeyCommands keys = new KeyCommands();
    private int buttons;
    private boolean motionPending;
    private volatile boolean closing;
    private volatile boolean foreground = true;
    private volatile Selector selector;
    private volatile boolean keyboard;

    Transport(Wire wire, Listener listener) {
        this.wire = wire;
        this.listener = listener;
    }

    Listener listener() { return listener; }

    boolean keyCommand(int operation, byte... value) {
        boolean queued = keyboard && keys.enqueue(operation, value);
        if (queued) wake();
        return queued;
    }

    boolean reviseText(String previous, String next, int extraBackspaces) {
        boolean queued = keyboard && keys.reviseText(previous, next, extraBackspaces);
        if (queued) wake();
        return queued;
    }

    void finishKeys() {
        if (keyboard) {
            keys.finish();
            wake();
        }
    }

    void releaseKeys() {
        if (keyboard) {
            keys.release();
            wake();
        }
    }

    void setForeground(boolean value) {
        foreground = value;
        wake();
    }

    void move(int axis, float x, float y) {
        boolean notify;
        synchronized (this) {
            boolean changedX = accumulate(axis, x);
            boolean changedY = accumulate(axis + 1, y);
            notify = markMotion(changedX || changedY);
        }
        if (notify) wake();
    }

    void button(int mask, boolean down) {
        pointer(0, 0, mask, down);
    }

    void pointer(double dx, double dy, int mask, boolean down) {
        boolean notify;
        synchronized (this) {
            boolean changedX = accumulate(0, dx);
            boolean changedY = accumulate(1, dy);
            int updated = down ? buttons | mask : buttons & ~mask;
            notify = markMotion(changedX || changedY || updated != buttons);
            buttons = updated;
        }
        if (notify) wake();
    }

    void close() {
        closing = true;
        wake();
    }

    private void wake() {
        Selector active = selector;
        if (active != null) {
            active.wakeup();
        }
    }

    private boolean accumulate(int axis, double pixels) {
        double units = 256.0 * pixels + remainder[axis];
        int whole = (int) units;
        remainder[axis] = units - whole;
        totals[axis] += whole;
        return whole != 0;
    }

    // Callers hold the state lock. One wake is enough while a snapshot is pending.
    private boolean markMotion(boolean changed) {
        boolean notify = changed && !motionPending;
        motionPending |= changed;
        return notify;
    }

    @Override public void run() {
        try (DatagramChannel channel = DatagramChannel.open(); Selector poll = Selector.open()) {
            channel.configureBlocking(false);
            channel.connect(wire.address);
            channel.register(poll, SelectionKey.OP_READ);
            selector = poll;
            exchange(channel, poll);
        } catch (IOException | GeneralSecurityException error) {
            if (!closing) {
                listener.ended();
            }
        } finally {
            selector = null;
        }
    }

    private void exchange(DatagramChannel channel, Selector poll)
            throws IOException, GeneralSecurityException {
        ByteBuffer received = Wire.littleEndian(new byte[Wire.SIZE + 1]);
        long started = System.nanoTime();
        long lastSent = -KEEPALIVE_NS;
        long lastPing = -PING_NS;
        long lastPong = 0;
        long retryAt = 0;
        int pingSequence = 0;
        int sequence = 0;
        boolean connected = false;
        double[] samples = new double[120];
        int sampleIndex = 0;
        int sampleCount = 0;
        int[] report = new int[4];
        int[] snapshot = new int[4];

        while (!closing) {
            long now = System.nanoTime() - started;
            for (int i = 0; i < 16; i++) {
                received.clear();
                if (channel.read(received) <= 0) break;
                received.flip();
                if (received.remaining() != Wire.SIZE) continue;
                int echoedSequence = received.getInt(8);
                if (received.get(2) == Wire.ACK) {
                    ByteBuffer ack = wire.reply(received, Wire.ACK, echoedSequence);
                    if (ack != null && keys.acceptAck(echoedSequence, ack.getInt(0)) && ack.get(4) == 0) {
                        listener.commandRejected();
                    }
                    continue;
                }
                ByteBuffer pong = pingSequence == 0 ? null : wire.reply(received, Wire.PONG, pingSequence);
                if (pong != null) {
                    keyboard = (pong.get(1) & 1) != 0;
                    listener.receiverState(pong.get(0) != 0, keyboard);
                    pingSequence = 0;
                    connected = true;
                    lastPong = System.nanoTime() - started;
                    samples[sampleIndex] = (lastPong - lastPing) / 1_000_000.0;
                    sampleIndex = (sampleIndex + 1) % samples.length;
                    sampleCount = Math.min(sampleCount + 1, samples.length);
                    double[] sorted = Arrays.copyOf(samples, sampleCount);
                    Arrays.sort(sorted);
                    double median = percentile(sorted, 0.50);
                    double tail = percentile(sorted, 0.99);
                    listener.status(true, String.format(java.util.Locale.ROOT,
                            "Wi-Fi round trip  ·  p50 %.1f ms  ·  p99 %.1f ms  ·  %d samples",
                            median, tail, sampleCount));
                    if (keyboard && sequence < Wire.LAST_SEQUENCE) {
                        report[0] = (int) (median * 1000);
                        report[1] = (int) (tail * 1000);
                        report[2] = sampleCount;
                        channel.write(wire.encode(Wire.REPORT, ++sequence, report, 0));
                    }
                }
            }
            if (connected && now - lastPong > OFFLINE_NS) {
                connected = false;
                keyboard = false;
                keys.abandon();
                button(3, false);
                listener.status(false, "Waiting for the Windows receiver…");
            }
            long idleInterval = foreground ? KEEPALIVE_NS : PING_NS;
            boolean ping = now - lastPing >= PING_NS;
            boolean sendSnapshot;
            int snapshotButtons;
            synchronized (this) {
                sendSnapshot = now >= retryAt && (ping || motionPending || now - lastSent >= idleInterval);
                if (sendSnapshot) {
                    System.arraycopy(totals, 0, snapshot, 0, totals.length);
                    motionPending = false;
                }
                snapshotButtons = buttons;
            }
            if (sendSnapshot) {
                if (sequence == Wire.LAST_SEQUENCE) throw new IOException("Session sequence exhausted");
                ByteBuffer packet = wire.encode(ping ? Wire.PING : Wire.MOTION,
                        ++sequence, snapshot, snapshotButtons);
                if (channel.write(packet) == Wire.SIZE) {
                    lastSent = now;
                    if (ping) {
                        pingSequence = sequence;
                        lastPing = now;
                    }
                } else {
                    retryAt = now + SEND_RETRY_NS;
                    synchronized (this) { motionPending = true; }
                }
            }
            if (keyboard && sequence < Wire.LAST_SEQUENCE && keys.nextSend() <= now) {
                byte[] command = keys.packet(sequence + 1, now);
                if (command != null) channel.write(wire.encodeBody(Wire.COMMAND, ++sequence, command));
            }
            long nextSend;
            synchronized (this) {
                nextSend = motionPending ? retryAt : Math.max(retryAt, lastSent + idleInterval);
            }
            if (nextSend <= now) continue;
            long nextPing = Math.max(lastPing + PING_NS, retryAt);
            long nextCommand = keyboard ? keys.nextSend() : Long.MAX_VALUE;
            long wait = Math.min(Math.min(nextSend, nextPing), nextCommand) - (System.nanoTime() - started);
            poll.select(Math.max(1, (wait + 999_999) / 1_000_000));
            poll.selectedKeys().clear();
        }
        if (sequence < Wire.LAST_SEQUENCE) {
            synchronized (this) {
                System.arraycopy(totals, 0, snapshot, 0, totals.length);
            }
            channel.write(wire.encode(Wire.MOTION, sequence + 1, snapshot, 0));
        }
    }

    private static double percentile(double[] sorted, double fraction) {
        return sorted[(int) Math.ceil(fraction * sorted.length) - 1];
    }
}
