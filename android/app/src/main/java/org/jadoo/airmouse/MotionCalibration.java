package org.jadoo.airmouse;

final class MotionCalibration {
    private static final long WINDOW_NS = 1_000_000_000;
    private static final double MOVING = 0.08;
    private long started;
    private int count;
    private double x;
    private double y;
    private double z;

    double[] read(double vx, double vy, double vz, long time) {
        double speed = Math.hypot(Math.hypot(vx, vy), vz);
        if (!Double.isFinite(speed) || speed > MOVING) {
            started = 0;
            count = 0;
            x = y = z = 0;
            return null;
        }
        if (started == 0) started = time;
        x += vx;
        y += vy;
        z += vz;
        count++;
        if (count < 20 || time - started < WINDOW_NS) return null;
        return new double[]{x / count, y / count, z / count};
    }
}
