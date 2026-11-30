package org.jadoo.airmouse;

import java.util.ArrayList;
import java.util.Arrays;

public final class MonoInteractionTest {
    public static void main(String[] args) {
        gestures();
        twoFingerScroll();
        motionSettings();
        commands();
        liveCommands();
        System.out.println("MONO interaction checks passed");
    }

    private static void gestures() {
        var events = new ArrayList<String>();
        var gesture = new TouchpadGestures(new TouchpadGestures.Listener() {
            @Override public void tap(int button) { events.add("tap " + button); }
            @Override public void drag(boolean down) { events.add("drag " + down); }
        }, true);
        gesture.begin(1000, 5, 5);
        gesture.end(1050);
        check(events.isEmpty(), "a single surface tap sent a click");
        gesture.begin(1150, 6, 7);
        gesture.end(1200);
        check(events.equals(Arrays.asList("tap 1")), "double tap did not send exactly one click");
        gesture.begin(1400, 5, 5);
        gesture.end(1450);
        gesture.begin(1500, 5, 5);
        check(events.size() == 1, "touching the second tap started a drag without movement");
        gesture.motion(12, 1);
        gesture.cancel();
        gesture.begin(2000, 0, 0);
        gesture.added(2);
        gesture.end(2100);
        gesture.begin(3000, 0, 0);
        gesture.added(2);
        gesture.motion(10, 5);
        gesture.end(3100);
        gesture.begin(4000, 0, 0);
        gesture.added(2);
        gesture.disqualifyTap();
        gesture.end(4090);
        check(events.equals(Arrays.asList("tap 1", "drag true", "drag false", "tap 2")), "tap, drag, scroll or cancel state regressed");

        var air = new TouchpadGestures(new TouchpadGestures.Listener() {
            @Override public void tap(int button) { events.add("air click"); }
            @Override public void drag(boolean down) { throw new AssertionError("Air clutch started a Touchpad drag"); }
        }, false);
        air.begin(1000, 5, 5);
        air.end(1300);
        air.begin(1350, 6, 7);
        air.end(1390);
        check(events.size() == 4, "holding the clutch counted toward a click");
        air.begin(1450, 5, 5);
        air.end(1500);
        check(events.size() == 5 && events.get(4).equals("air click"), "Air double tap did not click");
    }

    private static void twoFingerScroll() {
        var events = new ArrayList<String>();
        var gesture = new TouchpadGestures.TwoFinger(new TouchpadGestures.TwoFinger.Output() {
            @Override public void scroll(float dx, float dy) { events.add("scroll " + dx + " " + dy); }
            @Override public boolean zoom(int wheel) { return events.add("zoom " + wheel); }
        });
        gesture.move(0, 2, 4, true);
        check(events.isEmpty(), "wheel started from small inadvertent movement");
        gesture.move(0, 7, 14, true);
        check(events.equals(Arrays.asList("scroll 0.0 -18.0")), "uneven fingers lost initial scroll or became zoom");
        gesture.move(4, -4, 32, true);
        check(events.get(1).equals("scroll 8.0 8.0"), "wheel did not stay locked to scroll after a span change");
        gesture.reset();
        gesture.move(0, 0, -15, true);
        check(events.get(2).equals("zoom -120"), "opposing motion did not zoom");
        gesture.reset();
        gesture.move(0, -9, 0, false);
        check(events.get(3).equals("scroll 0.0 18.0"), "keyboard capability disabled Touchpad scroll");
    }

    private static void motionSettings() {
        var posture = new Posture();
        check(posture.observe(0, 0, 10, 1_000_000_000) == Posture.NONE, "switched immediately while repositioning");
        check(posture.observe(0, 0, 10, 1_550_000_000) == Posture.PAD, "stable flat posture did not select touchpad");
        check(posture.observe(0, 8, 6, 2_000_000_000) == Posture.NONE, "transition pose switched modes");
        check(posture.observe(0, 10, 0, 2_500_000_000L) == Posture.NONE, "raised phone switched before settling");
        check(posture.observe(0, 10, 0, 3_100_000_000L) == Posture.AIR, "stable upright posture did not select air mouse");
        var calibration = new MotionCalibration();
        for (int i = 1; i < 101; i++) {
            check(calibration.read(.01, -.02, .03, i * 10_000_000L) == null, "calibration finished before a full sample window");
        }
        double[] values = calibration.read(.01, -.02, .03, 1_010_000_000);
        check(values != null && Math.abs(values[1] + .02) < 1e-7, "calibration returned the wrong bias");
        check(calibration.read(1, 0, 0, 1_020_000_000) == null, "movement did not interrupt calibration");
    }

    private static void commands() {
        var keys = new KeyCommands();
        check(keys.reviseText("", "abcde🙂z", 0), "could not queue Unicode");
        byte[] first = keys.packet(10, 0).clone();
        check(first[5] == 10, "split a surrogate pair between datagrams");
        check(keys.packet(11, 20_000_000) == null, "resent a command too early");
        check(Arrays.equals(first, keys.packet(12, 35_000_000)), "retry changed the command identifier or payload");
        check(!keys.acceptAck(9, 1) && !keys.acceptAck(12, 2), "accepted an unrelated ack");
        check(keys.acceptAck(10, 1), "rejected an earlier ack for the current command");
        byte[] second = keys.packet(13, 35_000_000);
        check(second[5] == 6, "did not keep the Unicode pair intact");
        keys.release();
        check(keys.acceptAck(13, 2), "release canceled the in-flight command");
        check(keys.packet(14, 35_000_000)[4] == KeyCommands.RELEASE, "release did not clear the command queue");
        keys.abandon();
        check(keys.packet(15, 80_000_000) == null, "carried an active command across a lost session");
    }

    private static void liveCommands() {
        var keys = new KeyCommands();
        check(keys.reviseText("a🙂", "a🌱z", 0), "could not queue a Unicode correction");
        keys.finish();
        byte[] erase = keys.packet(1, 0);
        check(erase[4] == KeyCommands.CHORD && erase[7] == 0x08, "correction must erase whole old characters first");
        check(keys.acceptAck(1, 1), "Backspace was not acknowledged");
        byte[] replacement = keys.packet(2, 0);
        check(replacement[4] == KeyCommands.TEXT && replacement[5] == 6
                && Wire.littleEndian(replacement).getChar(6) == "🌱".charAt(0), "correction split the new surrogate pair");
        check(keys.acceptAck(2, 2), "replacement was not acknowledged");
        check(keys.packet(3, 0)[4] == KeyCommands.RELEASE, "navigation reordered the final live edit");

        keys.abandon();
        check(!keys.reviseText("a".repeat(128), "b", 0), "oversized rewrite should fail atomically");
        check(keys.packet(4, 0) == null, "failed live edit queued destructive partial backspaces");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
