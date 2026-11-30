package org.jadoo.airmouse;

import java.util.ArrayList;
import java.util.List;

public final class AirMouseMotionTest {
    private static final long MS = 1_000_000;
    private static final double GRAVITY = 9.81;

    public static void main(String[] args) {
        clutchAndDeadZone();
        tiltCompensation();
        sensitivityAndAcceleration();
        clickRewindAndFreeze();
        staleAndOutOfOrderSamples();
        System.out.println("Air mouse motion checks passed");
    }

    private static void clutchAndDeadZone() {
        var run = new Run();
        run.samples(30, 0, 0, -1);
        check(run.events.isEmpty(), "unheld clutch moved the pointer");
        run.motion.setEngaged(true, run.time);
        run.samples(30, 0.01, -0.01, 0.01);
        check(run.events.isEmpty(), "dead zone emitted motion");
        run.samples(60, 0, 0, -0.5);
        check(run.x() > 50, "positive yaw did not move to the right");
        int count = run.events.size();
        run.motion.setEngaged(false, run.time);
        run.samples(30, 0, 0, -1);
        check(run.events.size() == count, "motion continued after clutch release");
        run.motion.setAlwaysOn(true, run.time);
        run.samples(10, 0, 0, -1);
        check(run.events.size() > count, "always-on mode did not move");
        run.motion.stop();
        count = run.events.size();
        run.samples(10, 0, 0, -1);
        check(run.events.size() == count, "stopped listener emitted late motion");

        var bias = new Run();
        bias.samples(900, 0, 0, 0.035);
        bias.motion.setEngaged(true, bias.time);
        bias.samples(100, 0, 0, 0.035);
        check(bias.events.isEmpty(), "rest calibration did not remove gyro bias");
    }

    private static void tiltCompensation() {
        var faceUp = new Run();
        faceUp.motion.setEngaged(true, faceUp.time);
        faceUp.samples(80, 0.8, 0, -0.4);
        check(faceUp.x() > 0 && faceUp.y() < 0, "pointer directions are reversed");

        var upright = new Run();
        upright.gy = GRAVITY;
        upright.gz = 0;
        upright.motion.setEngaged(true, upright.time);
        upright.samples(80, 0.8, -0.4, 0);
        near(upright.x(), faceUp.x(), "upright yaw changed");
        near(upright.y(), faceUp.y(), "upright pitch changed");

        var rolled = new Run();
        rolled.gx = GRAVITY;
        rolled.gz = 0;
        rolled.motion.setEngaged(true, rolled.time);
        rolled.samples(80, -0.4, 0, -0.8);
        near(rolled.x(), faceUp.x(), "rolled yaw changed");
        near(rolled.y(), faceUp.y(), "rolled pitch changed");
    }

    private static void sensitivityAndAcceleration() {
        var normal = new Run();
        normal.motion.setEngaged(true, normal.time);
        normal.samples(120, 0, 0, -0.4);
        var sensitive = new Run();
        sensitive.motion.setSensitivity(1.5);
        sensitive.motion.setEngaged(true, sensitive.time);
        sensitive.samples(120, 0, 0, -0.4);
        near(sensitive.x(), 1.5 * normal.x(), "sensitivity gain did not scale motion");
        var fast = new Run();
        fast.motion.setEngaged(true, fast.time);
        fast.samples(120, 0, 0, -0.8);
        check(fast.x() > 2 * normal.x(), "flick gained no acceleration");
    }

    private static void clickRewindAndFreeze() {
        var run = new Run();
        run.motion.setEngaged(true, run.time);
        run.samples(36, 0, 0, -0.6);
        double beforeClick = run.x();
        double recent = run.events.stream().filter(e -> e.time > run.time - 60 * MS)
                .mapToDouble(Event::dx).sum();
        run.motion.button(1, true, run.time);
        Event press = run.events.get(run.events.size() - 1);
        check(press.button == 1 && press.down, "rewind and button down need one update");
        near(press.dx, -recent, "rewind included the wrong time window");
        near(run.x(), beforeClick - recent, "rewind moved in the wrong direction");
        run.samples(20, 0, 0, -1);
        near(run.x(), beforeClick - recent, "motion leaked through freeze");
        run.motion.button(1, false, run.time);
        Event release = run.events.get(run.events.size() - 1);
        check(release.button == 1 && !release.down && release.dx == 0, "release changed motion");
        run.samples(10, 0, 0, -0.6);
        check(run.x() > beforeClick - recent, "motion did not resume after freeze");
        run.motion.setEngaged(false, run.time);
        run.motion.button(2, true, run.time);
        near(run.events.get(run.events.size() - 1).dx, 0, "released clutch should commit aim");
    }

    private static void staleAndOutOfOrderSamples() {
        var run = new Run();
        run.motion.setEngaged(true, run.time);
        run.motion.gyro(0, 0, -1, run.time + 5 * MS);
        run.motion.gyro(0, 0, -1, run.time + 10 * MS);
        check(run.events.isEmpty(), "motion used missing gravity");
        run.samples(20, 0, 0, -1);
        int count = run.events.size();
        run.motion.gyro(0, 0, -1, run.time - 5 * MS);
        check(run.events.size() == count, "out-of-order sample moved the pointer");
        run.time += 200 * MS;
        run.motion.gyro(0, 0, -1, run.time);
        run.motion.gyro(0, 0, -1, run.time + 5 * MS);
        check(run.events.size() == count, "gap or stale gravity moved the pointer");
    }

    private static void near(double actual, double expected, String message) {
        check(Math.abs(actual - expected) < 1e-7, message + " (" + actual + " vs " + expected + ")");
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }

    private record Event(long time, double dx, double dy, int button, boolean down) { }

    private static final class Run {
        long time = 1_000 * MS;
        double gx;
        double gy;
        double gz = GRAVITY;
        final List<Event> events = new ArrayList<>();
        final AirMouseMotion motion = new AirMouseMotion((dx, dy, button, down) ->
                events.add(new Event(time, dx, dy, button, down)));

        void samples(int count, double x, double y, double z) {
            for (int i = 0; i < count; i++) {
                time += 5 * MS;
                motion.gravity(gx, gy, gz, time);
                motion.gyro(x, y, z, time);
            }
        }

        double x() {
            return events.stream().mapToDouble(Event::dx).sum();
        }

        double y() {
            return events.stream().mapToDouble(Event::dy).sum();
        }
    }
}
