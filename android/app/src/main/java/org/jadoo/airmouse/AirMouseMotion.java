package org.jadoo.airmouse;

final class AirMouseMotion {
    interface Output {
        void pointer(double dx, double dy, int button, boolean down);
    }

    private static final long MAX_SAMPLE_GAP_NS = 50_000_000;
    private static final long GRAVITY_MAX_AGE_NS = 150_000_000;
    private static final long REST_NS = 500_000_000;
    private static final long REWIND_NS = 60_000_000;
    private static final long FREEZE_NS = 100_000_000;
    private static final double DEAD_ZONE = 0.02;
    private static final double BASE_GAIN = 540;

    private final Output output;
    private final OneEuro yawFilter = new OneEuro();
    private final OneEuro pitchFilter = new OneEuro();
    private final long[] times = new long[512];
    private final double[] motionX = new double[times.length];
    private final double[] motionY = new double[times.length];
    private int next;
    private int count;
    private long lastGyro;
    private long lastGravity;
    private long restSince;
    private long frozenUntil;
    private long activeSince;
    private double upX;
    private double upY;
    private double upZ;
    private double biasX;
    private double biasY;
    private double biasZ;
    private double sensitivity = 1;
    private boolean engaged;
    private boolean alwaysOn;
    private boolean stopped;

    AirMouseMotion(Output output) {
        this.output = output;
    }

    synchronized void gravity(double x, double y, double z, long time) {
        double norm = Math.sqrt(x * x + y * y + z * z);
        if (time > lastGravity && norm > 1 && Double.isFinite(norm)) {
            upX = x / norm;
            upY = y / norm;
            upZ = z / norm;
            lastGravity = time;
        }
    }

    synchronized void gyro(double x, double y, double z, long time) {
        if (stopped || time <= lastGyro || !Double.isFinite(x + y + z)) {
            return;
        }
        long elapsed = time - lastGyro;
        lastGyro = time;
        if (elapsed > MAX_SAMPLE_GAP_NS) {
            restSince = 0;
            resetMotion();
            return;
        }

        double dt = elapsed * 1e-9;
        double vx = x - biasX;
        double vy = y - biasY;
        double vz = z - biasZ;
        double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
        boolean active = engaged || alwaysOn;
        if (speed < (active ? DEAD_ZONE : 0.05) && x * x + y * y + z * z < 0.08 * 0.08) {
            if (restSince == 0) {
                restSince = time;
            } else if (time - restSince >= REST_NS) {
                double weight = dt / (1.5 + dt);
                biasX += vx * weight;
                biasY += vy * weight;
                biasZ += vz * weight;
            }
        } else {
            restSince = 0;
        }
        long start = Math.max(activeSince, frozenUntil);
        if (!active || time <= start || lastGravity == 0
                || Math.abs(time - lastGravity) > GRAVITY_MAX_AGE_NS) {
            yawFilter.reset();
            pitchFilter.reset();
            return;
        }

        // Use the top edge for pointing and blend toward the back near upright,
        // where the top edge alone cannot define a stable horizontal axis.
        double blend = smoothStep((Math.abs(upY) - 0.75) / 0.2);
        double rightX = upZ + blend * upY;
        double rightY = -blend * upX;
        double rightZ = -upX;
        double rightLength = Math.sqrt(rightX * rightX + rightY * rightY + rightZ * rightZ);
        double yaw = -(vx * upX + vy * upY + vz * upZ);
        double pitch = -(vx * rightX + vy * rightY + vz * rightZ) / Math.max(0.25, rightLength);
        dt = Math.min(elapsed, time - start) * 1e-9;
        double filteredYaw = yawFilter.filter(deadZone(yaw), dt);
        double filteredPitch = pitchFilter.filter(deadZone(pitch), dt);
        double rate = Math.hypot(filteredYaw, filteredPitch);
        double gain = BASE_GAIN * sensitivity * (1 + 2 * rate / (1.5 + rate));
        double dx = filteredYaw * gain * dt;
        double dy = filteredPitch * gain * dt;
        if (dx != 0 || dy != 0) {
            output.pointer(dx, dy, 0, false);
            times[next] = time;
            motionX[next] = dx;
            motionY[next] = dy;
            next = (next + 1) % times.length;
            count = Math.min(count + 1, times.length);
        }
    }

    synchronized void setEngaged(boolean pressed, long time) {
        if (engaged != pressed) {
            engaged = pressed;
            if (!alwaysOn) {
                activeSince = time;
                resetMotion();
            }
        }
    }

    synchronized void setAlwaysOn(boolean value, long time) {
        if (alwaysOn != value) {
            alwaysOn = value;
            activeSince = time;
            resetMotion();
        }
    }

    synchronized void setSensitivity(double value) {
        sensitivity = value;
    }

    synchronized void setBias(double[] values) {
        biasX = values[0];
        biasY = values[1];
        biasZ = values[2];
    }

    synchronized void button(int mask, boolean down, long time) {
        if (stopped) {
            return;
        }
        double dx = 0;
        double dy = 0;
        if (down) {
            for (int i = 1; i <= count; i++) {
                int index = (next + times.length - i) % times.length;
                if (times[index] <= time - REWIND_NS) {
                    break;
                }
                dx -= motionX[index];
                dy -= motionY[index];
            }
            frozenUntil = Math.max(frozenUntil, time + FREEZE_NS);
            resetMotion();
        }
        output.pointer(dx, dy, mask, down);
    }

    synchronized void stop() {
        stopped = true;
    }

    private void resetMotion() {
        count = 0;
        yawFilter.reset();
        pitchFilter.reset();
    }

    private static double deadZone(double value) {
        double excess = Math.max(0, Math.abs(value) - DEAD_ZONE);
        return Math.copySign(excess * smoothStep(excess / 0.04), value);
    }

    private static double smoothStep(double value) {
        double x = Math.max(0, Math.min(1, value));
        return x * x * (3 - 2 * x);
    }

    private static final class OneEuro {
        private double previous;
        private double rate;
        private double value;

        double filter(double sample, double dt) {
            double derivative = (sample - previous) / dt;
            previous = sample;
            rate += weight(1, dt) * (derivative - rate);
            double cutoff = 1.7 + 0.9 * Math.abs(rate);
            value += weight(cutoff, dt) * (sample - value);
            return value;
        }

        void reset() {
            previous = 0;
            rate = 0;
            value = 0;
        }

        private static double weight(double cutoff, double dt) {
            double scaled = 2 * Math.PI * cutoff * dt;
            return scaled / (1 + scaled);
        }
    }
}
