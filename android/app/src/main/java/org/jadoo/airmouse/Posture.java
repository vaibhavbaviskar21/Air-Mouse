package org.jadoo.airmouse;

final class Posture {
    static final int NONE = 0;
    static final int AIR = 1;
    static final int PAD = 2;
    private static final long STABLE_NS = 550_000_000;
    private int candidate;
    private long since;

    int observe(float x, float y, float z, long time) {
        double norm = Math.hypot(Math.hypot(x, y), z);
        if (!Double.isFinite(norm) || norm < 1) return NONE;
        double ratio = Math.abs(z / norm);
        int pose = ratio > 0.89 ? PAD : ratio < 0.55 ? AIR : NONE;
        if (pose != candidate) {
            candidate = pose;
            since = time;
        }
        return time - since >= STABLE_NS ? candidate : NONE;
    }

    void reset() {
        candidate = NONE;
        since = 0;
    }
}
