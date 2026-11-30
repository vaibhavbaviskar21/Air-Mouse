package org.jadoo.airmouse;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;

final class KeyCommands {
    static final int DOWN = 1;
    static final int UP = 2;
    static final int RELEASE = 3;
    static final int TEXT = 4;
    static final int CHORD = 5;
    static final int LOCK = 6;
    static final int ZOOM = 7;
    private static final long RETRY_NS = 35_000_000;
    private static final int CAPACITY = 128;

    private final ArrayDeque<Entry> queued = new ArrayDeque<>();
    private final ByteBuffer buffer = Wire.littleEndian(new byte[18]);
    private Entry delivering;
    private int number;
    private int firstSequence;
    private int lastSequence;
    private long lastSend;

    synchronized boolean enqueue(int operation, byte... payload) {
        if (payload.length > 12 || queued.size() >= CAPACITY) return false;
        queued.add(new Entry(operation, payload));
        return true;
    }

    synchronized boolean reviseText(String previous, String next, int extraBackspaces) {
        int common = 0;
        while (common < previous.length() && common < next.length()) {
            int cp = previous.codePointAt(common);
            if (cp != next.codePointAt(common)) break;
            common += Character.charCount(cp);
        }
        return editText(extraBackspaces + previous.codePointCount(common, previous.length()), next.substring(common));
    }

    private boolean editText(int backspaces, String text) {
        if (backspaces < 0 || backspaces > CAPACITY || text.length() > 512
                || queued.size() + backspaces + (text.length() + 4) / 5 > CAPACITY) return false;
        for (int index = 0; index < backspaces; index++) {
            queued.add(new Entry(CHORD, new byte[]{0, 0x08, 0}));
        }
        for (int start = 0; start < text.length();) {
            int end = Math.min(start + 6, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            ByteBuffer codeUnits = Wire.littleEndian(new byte[(end - start) * 2]);
            for (int index = start; index < end; index++) codeUnits.putChar(text.charAt(index));
            queued.add(new Entry(TEXT, codeUnits.array()));
            start = end;
        }
        return true;
    }

    synchronized void release() {
        queued.clear();
        finish();
    }

    synchronized void finish() {
        Entry last = queued.peekLast();
        if (last == null || last.operation != RELEASE) queued.add(new Entry(RELEASE, new byte[0]));
    }

    synchronized void abandon() {
        queued.clear();
        delivering = null;
    }

    synchronized long nextSend() {
        if (delivering != null) return lastSend + RETRY_NS;
        return queued.isEmpty() ? Long.MAX_VALUE : 0;
    }

    synchronized byte[] packet(int sequence, long now) {
        if (delivering == null) {
            delivering = queued.poll();
            if (delivering == null) return null;
            number++;
            firstSequence = sequence;
        } else if (now < lastSend + RETRY_NS) {
            return null;
        }
        lastSend = now;
        lastSequence = sequence;
        buffer.clear();
        buffer.putInt(number).put((byte) delivering.operation).put((byte) delivering.data.length).put(delivering.data);
        while (buffer.hasRemaining()) buffer.put((byte) 0);
        return buffer.array();
    }

    synchronized boolean acceptAck(int sequence, int acknowledged) {
        if (delivering == null || sequence < firstSequence || sequence > lastSequence || acknowledged != number) return false;
        delivering = null;
        return true;
    }

    private record Entry(int operation, byte[] data) { }
}
