package org.jadoo.airmouse;

import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import java.util.function.Consumer;

final class AirMouseSensors implements SensorEventListener {
    final AirMouseMotion motion;
    private final SensorManager manager;
    private final HandlerThread thread = new HandlerThread("jadoo-sensors");
    private MotionCalibration calibration;
    private Consumer<double[]> calibrationResult;

    private AirMouseSensors(SensorManager manager, AirMouseMotion.Output output) {
        this.manager = manager;
        motion = new AirMouseMotion(output);
    }

    static boolean supported(SensorManager manager) {
        return manager != null && manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
                && manager.getDefaultSensor(Sensor.TYPE_GRAVITY) != null;
    }

    static AirMouseSensors start(SensorManager manager, AirMouseMotion.Output output,
            double sensitivity, boolean alwaysOn, double[] bias) {
        AirMouseSensors input = new AirMouseSensors(manager, output);
        input.motion.setSensitivity(sensitivity);
        input.motion.setAlwaysOn(alwaysOn, SystemClock.elapsedRealtimeNanos());
        input.motion.setBias(bias);
        input.thread.start();
        Handler handler = new Handler(input.thread.getLooper());
        handler.post(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
            } catch (SecurityException restricted) {
                // Sensor delivery can continue at normal priority.
            }
        });
        try {
            if (manager.registerListener(input, manager.getDefaultSensor(Sensor.TYPE_GRAVITY),
                    10_000, 0, handler)
                    && manager.registerListener(input, manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),
                    SensorManager.SENSOR_DELAY_FASTEST, 0, handler)) {
                return input;
            }
        } catch (SecurityException restricted) {
            // Some device policies block high-rate sensors.
        }
        input.close();
        return null;
    }

    static AirMouseSensors calibrate(SensorManager manager, Consumer<double[]> consumer) {
        AirMouseSensors input = new AirMouseSensors(manager, (x, y, button, down) -> { });
        input.calibration = new MotionCalibration();
        input.calibrationResult = consumer;
        input.thread.start();
        Handler handler = new Handler(input.thread.getLooper());
        try {
            if (manager.registerListener(input, manager.getDefaultSensor(Sensor.TYPE_GYROSCOPE),
                    10_000, 0, handler)) return input;
        } catch (SecurityException restricted) {
            // The device rejected sensor sampling.
        }
        input.close();
        return null;
    }

    void close() {
        motion.stop();
        manager.unregisterListener(this);
        thread.quitSafely();
    }

    @Override public void onSensorChanged(SensorEvent event) {
        float[] values = event.values;
        if (calibration != null) {
            if (calibrationResult != null) {
                double[] result = calibration.read(values[0], values[1], values[2], event.timestamp);
                if (result != null) {
                    calibrationResult.accept(result);
                    calibrationResult = null;
                }
            }
            return;
        }
        if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
            motion.gyro(values[0], values[1], values[2], event.timestamp);
        } else {
            motion.gravity(values[0], values[1], values[2], event.timestamp);
        }
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
}
