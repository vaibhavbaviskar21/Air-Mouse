package org.jadoo.airmouse;

import android.app.Activity;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.IOException;
import java.util.function.Consumer;

@SuppressWarnings("deprecation")
final class QrScanner extends SurfaceView implements SurfaceHolder.Callback {
    private final HandlerThread worker = new HandlerThread("air-qr");
    private final Consumer<String> onCode;
    private final Runnable onError;
    private final Handler handler;
    private final Activity activity;
    private final QRCodeReader reader = new QRCodeReader();
    private Camera camera;
    private long previous;
    private volatile boolean closed;

    QrScanner(Activity activity, Consumer<String> onCode, Runnable onError) {
        super(activity);
        this.activity = activity;
        this.onCode = onCode;
        this.onError = onError;
        setContentDescription("Camera preview for the Windows pairing QR code");
        worker.start();
        handler = new Handler(worker.getLooper());
        getHolder().addCallback(this);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        int rotation = activity.getWindowManager().getDefaultDisplay().getRotation();
        handler.post(() -> open(holder, rotation));
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        handler.post(this::release);
    }

    void close() {
        if (closed) return;
        closed = true;
        getHolder().removeCallback(this);
        handler.post(this::release);
        worker.quitSafely();
    }

    private void open(SurfaceHolder holder, int rotation) {
        if (closed || !holder.getSurface().isValid()) return;
        release();
        try {
            int index = rearCamera();
            camera = Camera.open(index);
            Camera.Parameters settings = camera.getParameters();
            Camera.Size size = settings.getPreviewSize();
            for (Camera.Size candidate : settings.getSupportedPreviewSizes()) {
                if (Math.abs(candidate.width - 640) < Math.abs(size.width - 640)) size = candidate;
            }
            settings.setPreviewSize(size.width, size.height);
            settings.setPreviewFormat(ImageFormat.NV21);
            if (settings.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                settings.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(settings);
            camera.setDisplayOrientation(displayOrientation(index, rotation));
            camera.setPreviewDisplay(holder);
            int width = size.width;
            int height = size.height;
            camera.setPreviewCallbackWithBuffer((data, source) -> {
                try {
                    long now = SystemClock.elapsedRealtime();
                    if (!closed && now - previous >= 200 && data != null) {
                        previous = now;
                        read(data, width, height);
                    }
                } finally {
                    if (!closed && data != null) source.addCallbackBuffer(data);
                }
            });
            camera.addCallbackBuffer(new byte[width * height * 3 / 2]);
            camera.addCallbackBuffer(new byte[width * height * 3 / 2]);
            camera.startPreview();
        } catch (IOException | RuntimeException unavailable) {
            release();
            activity.runOnUiThread(() -> { if (!closed) onError.run(); });
        }
    }

    private void read(byte[] data, int width, int height) {
        if (data.length < width * height) return;
        try {
            var image = new PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false);
            String contents = reader.decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
            if (contents.startsWith("air:") && contents.length() == 55) {
                activity.runOnUiThread(() -> { if (!closed) onCode.accept(contents.substring(4)); });
            }
        } catch (ReaderException ignored) {
            // The camera may not have a complete QR code in this frame.
        } finally {
            reader.reset();
        }
    }

    private static int rearCamera() {
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int index = 0; index < Camera.getNumberOfCameras(); index++) {
            Camera.getCameraInfo(index, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return index;
        }
        return 0;
    }

    private static int displayOrientation(int index, int rotation) {
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(index, info);
        int degrees = rotation * 90;
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            return (360 - (info.orientation + degrees) % 360) % 360;
        }
        return (info.orientation - degrees + 360) % 360;
    }

    private void release() {
        if (camera == null) return;
        Camera active = camera;
        camera = null;
        try {
            active.setPreviewCallbackWithBuffer(null);
            active.stopPreview();
        } catch (RuntimeException alreadyStopped) {
            // The preview may have stopped when the surface was removed.
        } finally {
            active.release();
        }
    }
}
