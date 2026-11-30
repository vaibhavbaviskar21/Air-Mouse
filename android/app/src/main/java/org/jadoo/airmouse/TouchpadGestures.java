package org.jadoo.airmouse;

final class TouchpadGestures {
    interface Listener {
        void tap(int button);
        void drag(boolean down);
    }

    private static final long TAP_MS = 230;
    private static final long DOUBLE_TAP_MS = 300;
    private static final float SLOP_DP = 3;
    private final Listener listener;
    private final boolean allowDrag;
    private long started;
    private long lastTap = -DOUBLE_TAP_MS;
    private float downX;
    private float downY;
    private float tapX;
    private float tapY;
    private float distance;
    private int fingers;
    private boolean secondTap;
    private boolean dragging;

    TouchpadGestures(Listener listener, boolean allowDrag) {
        this.listener = listener;
        this.allowDrag = allowDrag;
    }

    void begin(long time, float x, float y) {
        started = time;
        downX = x;
        downY = y;
        fingers = 1;
        distance = 0;
        secondTap = time - lastTap < DOUBLE_TAP_MS && Math.hypot(x - tapX, y - tapY) <= 32;
        lastTap = -DOUBLE_TAP_MS;
    }

    void added(int count) {
        fingers = Math.max(fingers, count);
        if (count > 1) secondTap = false;
        if (count > 1 && dragging) {
            dragging = false;
            listener.drag(false);
            distance = SLOP_DP;
        }
    }

    boolean motion(float dx, float dy) {
        if (dx != 0 || dy != 0) distance += (float) Math.hypot(dx, dy);
        if (allowDrag && secondTap && !dragging && distance >= SLOP_DP) {
            dragging = true;
            listener.drag(true);
        }
        return dragging || distance >= SLOP_DP;
    }

    int maximumFingers() { return fingers; }

    void end(long time) {
        if (dragging) {
            listener.drag(false);
        } else if (time - started <= TAP_MS && distance < SLOP_DP) {
            if (fingers == 2 && allowDrag) listener.tap(2);
            if (fingers == 1 && secondTap) listener.tap(1);
            else if (fingers == 1) {
                lastTap = time;
                tapX = downX;
                tapY = downY;
            }
        }
        fingers = 0;
        secondTap = false;
        dragging = false;
    }

    void cancel() {
        if (dragging) listener.drag(false);
        fingers = 0;
        secondTap = false;
        dragging = false;
        lastTap = -DOUBLE_TAP_MS;
    }

    void disqualifyTap() { distance = SLOP_DP; }

    static final class TwoFinger {
        interface Output {
            void scroll(float dx, float dy);
            boolean zoom(int wheel);
        }

        private static final float SCROLL_GAIN = 2;
        private static final float PINCH_DP = 14;
        private final Output output;
        private float x;
        private float y;
        private float span;
        private boolean scrolling;
        private boolean zooming;

        TwoFinger(Output output) { this.output = output; }

        void reset() {
            x = y = span = 0;
            scrolling = zooming = false;
        }

        boolean move(float dx, float dy, float spanChange, boolean canZoom) {
            if (scrolling) {
                output.scroll(dx * SCROLL_GAIN, -dy * SCROLL_GAIN);
                return true;
            }
            span += spanChange;
            if (!zooming) {
                x += dx;
                y += dy;
                double translation = Math.hypot(x, y);
                // One finger leading the other changes span as well as moving the midpoint.
                // Treat that as scrolling and reserve zoom for mostly opposed motion.
                boolean opposed = canZoom && translation < Math.abs(span) * 0.35f;
                if (!opposed && translation >= SLOP_DP) {
                    scrolling = true;
                    output.scroll(x * SCROLL_GAIN, -y * SCROLL_GAIN);
                    return true;
                }
                zooming = opposed && Math.abs(span) >= PINCH_DP;
            }
            if (zooming && Math.abs(span) >= PINCH_DP) {
                if (output.zoom(span < 0 ? -120 : 120)) span = 0;
            }
            return zooming || Math.abs(span) >= 6;
        }
    }
}
