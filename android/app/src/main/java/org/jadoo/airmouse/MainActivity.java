package org.jadoo.airmouse;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.hardware.SensorManager;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.net.wifi.WifiManager;
import android.net.nsd.NsdManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.security.GeneralSecurityException;

public final class MainActivity extends Activity {
    private enum Screen { WELCOME, DEVICES, SCAN, AIR, AIR_SETUP, PAD, KEYBOARD, SETTINGS, TUNING, APPEARANCE, GUIDE, DIAGNOSTICS, ABOUT }
    private enum Link { IDLE, CONNECTING, CONNECTED, RECONNECTING, FAILED }

    private static final long CONNECT_TIMEOUT_MS = 7000;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences preferences;
    private Mono mono;
    private Screen screen;
    private Screen returnToDevices = Screen.AIR;
    private Link link = Link.IDLE;
    private String feedback;
    private String receiver;
    private String timing;
    private Transport transport;
    private SensorManager sensors;
    private AirMouseSensors air;
    private WifiManager.WifiLock wifi;
    private boolean foreground;
    private boolean paused;
    private boolean desktopPaused;
    private boolean keyboardReady;
    private boolean clutch;
    private boolean clutchPractice;
    private boolean airAvailable;
    private AirMouseSensors calibration;
    private int calibrationGeneration;
    private String calibrationMessage;
    private TextView calibrationStatus;
    private boolean postureListening;
    private final Posture posture = new Posture();
    private final SensorEventListener postureListener = new SensorEventListener() {
        @Override public void onSensorChanged(SensorEvent event) {
            if (!postureListening || clutch || pointers != 0 || mouseHeld != 0 || !inputReady()) {
                posture.reset();
                return;
            }
            float[] g = event.values;
            int value = posture.observe(g[0], g[1], g[2], event.timestamp);
            if (value == Posture.AIR) show(Screen.AIR);
            else if (value == Posture.PAD) show(Screen.PAD);
        }
        @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    };
    private KeyboardPanel keyboardPanel;
    private boolean openKeyboard;
    private QrScanner scanner;
    private NearbyComputers discovery;
    private LinearLayout nearby;
    private TextView statusLabel;
    private TextView latencyLabel;
    private TextView diagnosticsLabel;
    private FrameLayout clutchSurface;
    private TextView clutchLabel;
    private TextView clutchDetail;
    private Runnable endTap;
    private int pendingTap;
    private int mouseHeld;
    private int pointers;
    private float lastX;
    private float lastY;
    private float lastSpan;
    private float swipeTravel;
    private boolean switchedApps;
    private float clutchX;
    private float clutchY;
    private final TouchpadGestures airTaps = new TouchpadGestures(new TouchpadGestures.Listener() {
        @Override public void tap(int button) { pulse(button); }
        @Override public void drag(boolean down) { }
    }, false);
    private final TouchpadGestures gestures = new TouchpadGestures(new TouchpadGestures.Listener() {
        @Override public void tap(int button) { pulse(button); }
        @Override public void drag(boolean down) {
            if (down) finishTap();
            if (transport != null) transport.button(1, down);
        }
    }, true);
    private final TouchpadGestures.TwoFinger twoFinger = new TouchpadGestures.TwoFinger(new TouchpadGestures.TwoFinger.Output() {
        @Override public void scroll(float dx, float dy) { transport.move(2, dx, dy); }
        @Override public boolean zoom(int wheel) {
            return transport.keyCommand(KeyCommands.ZOOM, (byte) wheel, (byte) (wheel >> 8));
        }
    });

    @Override public void onCreate(Bundle saved) {
        setTheme(R.style.Theme_Air);
        super.onCreate(saved);
        preferences = getPreferences(MODE_PRIVATE);
        sensors = getSystemService(SensorManager.class);
        airAvailable = AirMouseSensors.supported(sensors);
        screen = preferences.getBoolean("welcomed", false) ? Screen.DEVICES : Screen.WELCOME;
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
        }
        render();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (transport != null) transport.setForeground(true);
        syncInput();
        if (hasNavigation() || screen == Screen.SCAN) render();
        else if (screen == Screen.DEVICES) startDiscovery();
    }

    @Override protected void onPause() {
        foreground = false;
        closeScanner();
        stopDiscovery();
        cancelCalibration();
        releaseControls();
        if (transport != null) transport.setForeground(false);
        syncInput();
        super.onPause();
    }

    @Override protected void onDestroy() {
        closeScanner();
        stopDiscovery();
        cancelCalibration();
        if (transport != null) transport.close();
        transport = null;
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        releaseControls();
        if (isCalibrationScreen()) cancelCalibration();
        render();
    }

    @Override public void onBackPressed() {
        switch (screen) {
            case WELCOME -> finish();
            case SCAN -> show(Screen.DEVICES);
            case AIR_SETUP -> show(Screen.AIR);
            case DEVICES -> {
                if (link == Link.CONNECTED || link == Link.RECONNECTING) show(returnToDevices);
                else if (transport != null) disconnect(null);
                else show(Screen.WELCOME);
            }
            case TUNING, APPEARANCE, GUIDE, DIAGNOSTICS, ABOUT -> show(Screen.SETTINGS);
            case SETTINGS, KEYBOARD -> show(lastControl());
            default -> show(Screen.DEVICES);
        }
    }

    private Screen lastControl() {
        return airAvailable && !preferences.getString("control", "AIR").equals("PAD") ? Screen.AIR : Screen.PAD;
    }

    private void show(Screen next) {
        if (next == screen) {
            if (keyboardPanel != null) keyboardPanel.focus();
            return;
        }
        boolean finishingKeyboard = keyboardPanel != null && inputReady();
        if (finishingKeyboard) keyboardPanel.close();
        releaseControls(finishingKeyboard);
        if (isCalibrationScreen()) cancelCalibration();
        if (screen == Screen.AIR) clutchPractice = false;
        if (next == Screen.DEVICES && hasNavigation()) returnToDevices = screen;
        if (next == Screen.AIR || next == Screen.PAD) {
            preferences.edit().putString("control", next.name()).apply();
        }
        screen = next;
        openKeyboard = next == Screen.KEYBOARD;
        syncInput();
        render();
    }

    private boolean hasNavigation() {
        return screen != Screen.WELCOME && screen != Screen.DEVICES && screen != Screen.SCAN;
    }

    private void render() {
        closeScanner();
        stopDiscovery();
        nearby = null;
        mono = new Mono(this, preferences.getString("appearance", "System"));
        statusLabel = null;
        latencyLabel = null;
        diagnosticsLabel = null;
        clutchSurface = null;
        clutchLabel = null;
        clutchDetail = null;
        if (keyboardPanel != null) keyboardPanel.detach();
        keyboardPanel = null;
        calibrationStatus = null;
        LinearLayout root = mono.column();
        root.setBackgroundColor(mono.background);
        root.setFocusableInTouchMode(true);
        int inset = mono.dp(Mono.INSET);
        root.setPadding(inset, 0, inset, mono.dp(12));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                android.view.WindowInsetsController controller = view.getWindowInsetsController();
                if (controller != null) {
                    int flags = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(mono.dark ? 0 : flags, flags);
                }
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(inset + bars.left, bars.top, inset + bars.right, mono.dp(12) + bars.bottom);
                return insets;
            });
        } else {
            getWindow().setStatusBarColor(mono.background);
            getWindow().setNavigationBarColor(mono.background);
        }
        header(root);
        switch (screen) {
            case WELCOME -> welcome(root);
            case AIR, PAD -> control(root, screen == Screen.AIR);
            default -> {
                ScrollView scroll = new ScrollView(this);
                scroll.setFillViewport(true);
                scroll.setVerticalScrollBarEnabled(false);
                LinearLayout content = mono.column();
                scroll.addView(content);
                root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
                switch (screen) {
                    case DEVICES -> devices(content);
                    case SCAN -> scanner(content);
                    case KEYBOARD -> keyboard(content);
                    case SETTINGS -> settings(content);
                    case AIR_SETUP -> airSetup(content);
                    case TUNING -> tuning(content);
                    case APPEARANCE -> appearance(content);
                    case GUIDE -> guide(content);
                    case DIAGNOSTICS -> diagnostics(content);
                    case ABOUT -> about(content);
                    default -> { }
                }
            }
        }
        if (hasNavigation()) navigation(root);
        setContentView(root);
        root.requestApplyInsets();
        root.requestFocus();
        if (openKeyboard && keyboardPanel != null) {
            openKeyboard = false;
            keyboardPanel.focus();
        }
        if (screen == Screen.DEVICES) startDiscovery();
    }

    private void header(LinearLayout root) {
        if (screen == Screen.AIR || screen == Screen.PAD || screen == Screen.KEYBOARD) {
            controlHeader(root);
            return;
        }
        LinearLayout row = mono.row();
        row.setMinimumHeight(mono.dp(60));
        TextView brand = mono.label("air.", 32, true);
        brand.setLetterSpacing(-0.07f);
        row.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        if (screen != Screen.WELCOME) {
            Button device = mono.button(connectionLabel(), false, () -> {
                if (screen == Screen.DEVICES || screen == Screen.SCAN) onBackPressed();
                else show(Screen.DEVICES);
            });
            statusLabel = device;
            row.addView(device);
        }
        root.addView(row);
        mono.divider(root);
    }

    private void controlHeader(LinearLayout root) {
        LinearLayout row = mono.row();
        int target = mono.dp(Mono.TARGET);
        ImageButton menu = mono.iconButton(R.drawable.ic_mono_menu, "Settings", () -> show(Screen.SETTINGS));
        menu.setPaddingRelative(0, 0, mono.dp(24), 0);
        row.addView(menu, new LinearLayout.LayoutParams(target, target));
        String title = switch (screen) {
            case AIR -> "Air mouse";
            case PAD -> "Touchpad";
            default -> "Keyboard";
        };
        TextView heading = mono.label(title, 19, true);
        heading.setPaddingRelative(mono.dp(40), 0, 0, 0);
        heading.setAccessibilityHeading(true);
        row.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton device = mono.iconButton(R.drawable.ic_mono_monitor, "Devices, " + connectionLabel(),
                () -> show(Screen.DEVICES));
        device.setPaddingRelative(mono.dp(24), 0, 0, 0);
        row.addView(device, new LinearLayout.LayoutParams(target, target));
        root.addView(row);
    }

    private String connectionLabel() {
        return switch (link) {
            case CONNECTED -> "Connected";
            case CONNECTING -> "Connecting";
            case RECONNECTING -> "Reconnecting";
            default -> "Devices";
        };
    }

    private void welcome(LinearLayout root) {
        LinearLayout center = mono.column();
        center.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = mono.label("Point.\nClick.\nControl.", 48, true);
        title.setLetterSpacing(-0.065f);
        center.addView(title);
        mono.space(center, 20);
        center.addView(mono.label("Use your phone as a precision pointer for Windows.", 16, false));
        root.addView(center, new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(mono.button("Pair a computer", true, () -> {
            preferences.edit().putBoolean("welcomed", true).apply();
            show(Screen.DEVICES);
        }), new LinearLayout.LayoutParams(-1, -2));
    }

    private void devices(LinearLayout content) {
        heading(content, link == Link.CONNECTED ? "Your computer" : "Connect a computer");
        if (link == Link.CONNECTED) {
            content.addView(mono.label(receiver, 22, true));
            mono.space(content, 8);
            content.addView(mono.label("Wi-Fi · Encrypted", 14, false));
            mono.space(content, 24);
            action(content, "Open controls", true, () -> show(lastControl()));
            action(content, "Disconnect", false, () -> disconnect("Disconnected. Get a fresh pairing code from Windows."));
            return;
        }
        content.addView(mono.label("Wi-Fi", 18, true));
        mono.space(content, 8);
        content.addView(mono.label("Open the Windows companion on the same network and enter its pairing code.", 15, false));
        if (feedback != null) {
            mono.space(content, 16);
            TextView note = mono.label(feedback, 14, true);
            note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            content.addView(note);
        }
        mono.space(content, 20);
        if (transport == null) {
            nearby = mono.column();
            content.addView(nearby);
            renderNearby(java.util.Collections.emptyList(), true);
            EditText code = new EditText(this);
            code.setHint("Pairing code");
            code.setTextColor(mono.text);
            code.setHintTextColor(mono.muted);
            code.setTextSize(16);
            code.setSingleLine();
            code.setSelectAllOnFocus(true);
            code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            code.setSaveEnabled(false);
            code.setPadding(mono.dp(12), 0, mono.dp(12), 0);
            code.setBackground(mono.shape(mono.surface, mono.line, Mono.RADIUS));
            content.addView(code, new LinearLayout.LayoutParams(-1, mono.dp(52)));
            action(content, "Connect", true, () -> connect(code.getText().toString(), code));
            if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
                action(content, "Scan pairing QR", false, this::requestScanner);
            }
        } else {
            action(content, "Cancel connection", false, () -> disconnect(null));
        }
        mono.space(content, 28);
        mono.divider(content);
        mono.space(content, 16);
        content.addView(mono.label("Bluetooth HID", 16, true));
        mono.space(content, 8);
        content.addView(mono.label("Unavailable in this build. Wi-Fi uses the encrypted Windows receiver.", 14, false));
        String previous = preferences.getString("lastReceiver", null);
        if (previous != null) {
            mono.space(content, 20);
            mono.divider(content);
            mono.space(content, 16);
            setting(content, previous, "Previously connected computer", () -> new AlertDialog.Builder(this,
                    mono.dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
                    .setTitle(previous)
                    .setMessage("Use a fresh pairing code from this computer to start a new session.")
                    .setNegativeButton("Close", null)
                    .setNeutralButton("Forget", (dialog, button) -> {
                        preferences.edit().remove("lastReceiver").apply();
                        render();
                    }).show());
        }
    }

    private void startDiscovery() {
        if (!foreground || nearby == null || discovery != null || transport != null) return;
        discovery = new NearbyComputers(getSystemService(NsdManager.class), this::runOnUiThread, this::renderNearby);
        discovery.start();
    }

    private void stopDiscovery() {
        if (discovery == null) return;
        discovery.close();
        discovery = null;
    }

    private void renderNearby(java.util.Collection<String> computers, boolean available) {
        if (nearby == null) return;
        nearby.removeAllViews();
        nearby.addView(mono.label("Nearby computers", 15, true));
        if (computers.isEmpty()) {
            mono.space(nearby, 8);
            nearby.addView(mono.label(available ? "No companion found yet" : "Discovery unavailable. Use a pairing code.", 13, false));
        } else {
            for (String name : computers) {
                action(nearby, name, false, () -> new AlertDialog.Builder(this, mono.dark
                        ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert)
                        .setTitle(name)
                        .setMessage("Open Pair a phone on this computer, then scan its QR or enter its pairing code.")
                        .setNegativeButton("Enter code", null)
                        .setPositiveButton("Scan QR", (dialog, button) -> requestScanner())
                        .show());
            }
        }
        mono.space(nearby, 16);
    }

    private void requestScanner() {
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            show(Screen.SCAN);
        } else {
            requestPermissions(new String[]{android.Manifest.permission.CAMERA}, 1);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != 1 || screen != Screen.DEVICES || transport != null) return;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
            show(Screen.SCAN);
        } else {
            feedback = "Camera permission was denied. You can enter the pairing code instead.";
            render();
        }
    }

    private void scanner(LinearLayout content) {
        heading(content, "Scan pairing QR");
        content.addView(mono.label("Point your camera at the code shown on the Windows companion.", 15, false));
        mono.space(content, 20);
        if (foreground) {
            scanner = new QrScanner(this, code -> {
                show(Screen.DEVICES);
                connect(code, null);
            }, () -> {
                feedback = "The camera is unavailable. Enter the pairing code instead.";
                show(Screen.DEVICES);
            });
            content.addView(scanner, new LinearLayout.LayoutParams(-1, mono.dp(280)));
        }
        action(content, "Enter code instead", false, () -> show(Screen.DEVICES));
    }

    private void closeScanner() {
        if (scanner == null) return;
        scanner.close();
        scanner = null;
    }

    private void control(LinearLayout root, boolean airMode) {
        LinearLayout status = mono.row();
        TextView computer = mono.label(link == Link.CONNECTED ? receiver : connectionLabel(), 12, false);
        computer.setSingleLine(true);
        computer.setEllipsize(TextUtils.TruncateAt.END);
        status.addView(computer, new LinearLayout.LayoutParams(0, -2, 1));
        latencyLabel = mono.label(linkTiming(), 12, false);
        status.addView(latencyLabel);
        root.addView(status, new LinearLayout.LayoutParams(-1, mono.dp(32)));

        LinearLayout actions = mono.row();
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if (airMode && airAvailable) {
            Button learn = mono.button(clutchPractice ? "Finish" : "Learn Air", false, () -> show(Screen.AIR_SETUP));
            learn.setBackground(mono.flatAction());
            LinearLayout.LayoutParams learnParams = new LinearLayout.LayoutParams(-2, -2);
            actions.addView(learn, learnParams);
        }
        if (link == Link.CONNECTED && !desktopPaused && (!airMode || airAvailable)) {
            Button pause = mono.button(paused ? "Resume" : "Pause", false, () -> {
                releaseControls();
                paused = !paused;
                syncInput();
                render();
            });
            pause.setBackground(mono.flatAction());
            actions.addView(pause);
        }
        if (actions.getChildCount() > 0) root.addView(actions);
        mono.space(root, 8);

        FrameLayout work = new FrameLayout(this);
        FrameLayout surface = new FrameLayout(this);
        if (!airMode) surface.setBackground(mono.shape(mono.surface, mono.surface, 24));
        LinearLayout center = mono.column();
        center.setGravity(Gravity.CENTER);
        if (airMode && getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE) {
            center.addView(mono.reticle(), new LinearLayout.LayoutParams(mono.dp(116), mono.dp(116)));
            mono.space(center, 20);
        }
        TextView instruction = mono.label(controlHint(airMode), 17, airMode);
        instruction.setGravity(Gravity.CENTER);
        center.addView(instruction);
        mono.space(center, 8);
        TextView detail = mono.label(controlDetail(airMode), 13, false);
        detail.setGravity(Gravity.CENTER);
        center.addView(detail);
        center.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        surface.addView(center, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        surface.setContentDescription(controlHint(airMode) + ". " + controlDetail(airMode));
        surface.setOnClickListener(view -> {
            if (!inputReady()) {
                if (!paused && link != Link.CONNECTED) show(Screen.DEVICES);
            } else if (airMode && air != null && !alwaysOn()) setClutch(!clutch, SystemClock.elapsedRealtimeNanos());
            else if (!airMode) pulse(1);
        });
        surface.setOnTouchListener((view, event) -> inputReady()
                && (airMode ? clutchTouch(view, event) : padTouch(view, event)));
        work.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        if (airMode) {
            int edge = leftHanded() ? Gravity.LEFT : Gravity.RIGHT;
            work.addView(scrollRail(), new FrameLayout.LayoutParams(mono.dp(52), -1, edge));
        }
        root.addView(work, new LinearLayout.LayoutParams(-1, 0, 1));
        if (airMode) {
            clutchSurface = surface;
            clutchLabel = instruction;
            clutchDetail = detail;
            refreshClutch();
        }
        mono.space(root, 16);
        LinearLayout buttons = mono.row();
        buttons.setBackground(mono.shape(mono.elevated, mono.elevated, 24));
        buttons.addView(mouseButton(leftHanded() ? 2 : 1), new LinearLayout.LayoutParams(0, -1, 1));
        View separator = new View(this);
        separator.setBackgroundColor(mono.line);
        buttons.addView(separator, new LinearLayout.LayoutParams(mono.dp(1), mono.dp(32)));
        buttons.addView(mouseButton(leftHanded() ? 1 : 2), new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(buttons, new LinearLayout.LayoutParams(-1, mono.dp(64)));
    }

    private String linkTiming() {
        if (link != Link.CONNECTED) return "";
        if (timing == null) return "Wi-Fi";
        int start = timing.indexOf("p50 ");
        int end = timing.indexOf(" ms", start + 4);
        return start < 0 || end < 0 ? "Wi-Fi" : timing.substring(start + 4, end + 3) + "  ·  Wi-Fi";
    }

    private View scrollRail() {
        TextView rail = mono.label("Scroll", 12, true);
        rail.setGravity(Gravity.CENTER);
        rail.setContentDescription("Vertical scroll, drag up or down");
        rail.setBackground(mono.shape(mono.surface, mono.line, 20));
        rail.setOnTouchListener(new View.OnTouchListener() {
            private float previous;

            @Override public boolean onTouch(View view, MotionEvent event) {
                if (!inputReady() || air == null) return false;
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    previous = event.getY();
                    view.requestUnbufferedDispatch(event);
                } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                    float y = event.getY();
                    transport.move(2, 0, (previous - y) / density());
                    previous = y;
                }
                return true;
            }
        });
        return rail;
    }

    private String controlHint(boolean airMode) {
        if (link != Link.CONNECTED) return link == Link.RECONNECTING ? "Reconnecting to Windows" : "Connect a computer to begin";
        if (desktopPaused) return "Input paused on Windows";
        if (paused) return "Input paused";
        if (!airMode) return "Swipe to move";
        if (!airAvailable) return "Gyroscope unavailable. Open Touchpad.";
        if (clutchPractice) return clutch ? "Aim at a target, then lift" : "Hold to aim";
        return clutch || alwaysOn() ? "Motion active" : "Hold & move";
    }

    private String controlDetail(boolean airMode) {
        if (!inputReady() || (airMode && !airAvailable)) return "";
        if (!airMode) return "Two fingers to scroll · Double-tap to click";
        if (clutchPractice) return "Lift to recenter · Double-tap to click";
        return alwaysOn() ? "Double-tap to click" : "Lift to stop · Double-tap to click";
    }

    private void refreshClutch() {
        if (clutchSurface == null) return;
        boolean active = inputReady() && air != null && (clutch || alwaysOn());
        clutchSurface.setBackground(active ? mono.shape(mono.surface, mono.line, 24) : null);
        String hint = controlHint(true);
        String detail = controlDetail(true);
        clutchSurface.setContentDescription(hint + ". " + detail);
        clutchLabel.setText(hint);
        clutchDetail.setText(detail);
    }

    private void navigation(LinearLayout root) {
        mono.space(root, 16);
        LinearLayout tabs = mono.row();
        tabs.setBackground(mono.shape(mono.elevated, mono.elevated, 24));
        tab(tabs, R.drawable.ic_mono_air, "Air mouse", Screen.AIR, airAvailable);
        tab(tabs, R.drawable.ic_mono_pad, "Touchpad", Screen.PAD, true);
        tab(tabs, R.drawable.ic_mono_keys, "Keyboard", Screen.KEYBOARD, true);
        tab(tabs, R.drawable.ic_mono_settings, "Settings", Screen.SETTINGS, true);
        root.addView(tabs, new LinearLayout.LayoutParams(-1, mono.dp(56)));
    }

    private void tab(LinearLayout tabs, int icon, String description, Screen next, boolean enabled) {
        boolean selected = screen == next || (next == Screen.AIR && screen == Screen.AIR_SETUP)
                || (next == Screen.SETTINGS && switch (screen) {
            case TUNING, APPEARANCE, GUIDE, DIAGNOSTICS, ABOUT -> true;
            default -> false;
        });
        FrameLayout item = new FrameLayout(this);
        ImageButton tab = mono.iconButton(icon, description, () -> show(next));
        tab.setPadding(0, 0, 0, mono.dp(4));
        tab.setColorFilter(selected ? mono.text : (mono.dark ? 0xff8b8b8b : mono.muted));
        tab.setSelected(selected);
        tab.setEnabled(enabled);
        tab.setAlpha(enabled ? 1f : 0.45f);
        item.addView(tab, new FrameLayout.LayoutParams(-1, -1));
        if (selected) {
            ImageView dot = mono.image(R.drawable.mono_tab_dot);
            dot.setColorFilter(mono.text);
            FrameLayout.LayoutParams dotLayout = new FrameLayout.LayoutParams(mono.dp(4), mono.dp(4),
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            dotLayout.bottomMargin = mono.dp(8);
            item.addView(dot, dotLayout);
        }
        tabs.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private void keyboard(LinearLayout content) {
        mono.space(content, 16);
        if (link == Link.CONNECTED) {
            content.addView(mono.label("Connected to " + receiver, 14, false));
        }
        if (inputReady() && keyboardReady) {
            keyboardPanel = new KeyboardPanel(mono, transport, this::inputReady);
            keyboardPanel.addTo(content);
        } else {
            mono.space(content, 16);
            String reason = desktopPaused ? "Resume input in the Windows companion."
                    : paused ? "Resume input from Air mouse or Touchpad."
                    : link != Link.CONNECTED ? "Connect a computer to send text or keys."
                    : "Keyboard input requires the updated Windows companion over Wi-Fi.";
            content.addView(mono.label(reason, 15, false));
        }
    }

    private void settings(LinearLayout content) {
        heading(content, "Settings");
        setting(content, "Motion tuning", "Sensitivity and motion activation", () -> show(Screen.TUNING));
        setting(content, "Appearance", preferences.getString("appearance", "System"), () -> show(Screen.APPEARANCE));
        setting(content, "Handedness", leftHanded() ? "Left-handed" : "Right-handed", () -> {
            releaseControls();
            preferences.edit().putBoolean("leftHanded", !leftHanded()).apply();
            render();
        });
        toggle(content, "Haptic feedback", "Vibrate when clutch or click engages", "haptics", true);
        if (airAvailable) toggle(content, "Automatic mode", "Air mouse upright, Touchpad flat", "posture", false);
        setting(content, "Gesture guide", "Pointing, scrolling and dragging", () -> show(Screen.GUIDE));
        setting(content, "Connection diagnostics", "Wi-Fi round-trip measurements", () -> show(Screen.DIAGNOSTICS));
        setting(content, "About and troubleshooting", "air. for Android and Windows", () -> show(Screen.ABOUT));
    }

    private void tuning(LinearLayout content) {
        heading(content, "Motion tuning");
        TextView value = mono.label("Sensitivity  " + sensitivity() + "%", 18, true);
        content.addView(value);
        mono.space(content, 8);
        SeekBar slider = new SeekBar(this);
        slider.setId(View.generateViewId());
        value.setLabelFor(slider.getId());
        slider.setMin(50);
        slider.setMax(200);
        slider.setProgress(sensitivity());
        slider.setMinHeight(mono.dp(Mono.TARGET));
        slider.setProgressTintList(ColorStateList.valueOf(mono.text));
        slider.setThumbTintList(ColorStateList.valueOf(mono.text));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                value.setText("Sensitivity  " + progress + "%");
                if (fromUser) preferences.edit().putInt("sensitivity", progress).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        content.addView(slider);
        mono.space(content, 16);
        toggle(content, "Always on", "Move without holding the clutch when Air mouse is open", "alwaysOn", false);
        setting(content, "Reset sensitivity", "Restore the default of 100%", () -> {
            preferences.edit().putInt("sensitivity", 100).apply();
            render();
        });
        if (airAvailable) addCalibrationAction(content);
        mono.space(content, 16);
        content.addView(mono.label("Hold the phone still with motion disengaged to let the gyro settle. Click stabilization is automatic.", 14, false));
    }

    private void airSetup(LinearLayout content) {
        heading(content, "Learn Air");
        if (!airAvailable) {
            detail(content, "Motion sensors unavailable", "This phone can still use Touchpad.");
            action(content, "Open Touchpad", true, () -> show(Screen.PAD));
            return;
        }
        detail(content, "Calibrate while still", "Lay the phone on a stable surface. Tap Calibrate gyroscope and wait for confirmation before picking it up.");
        addCalibrationAction(content);
        mono.space(content, 24);
        detail(content, "Hold to aim, lift to reset", "Hold the center pad with your thumb and make small turns with your wrist. Lift your thumb to reposition the phone without moving the pointer. Aim at a harmless target, then lift to steady the pointer before clicking.");
        detail(content, "Scroll with the side rail", "Move the pointer over the window you want to scroll, then slide your thumb up or down on the narrow rail beside the pad.");
        if (link == Link.CONNECTED) {
            action(content, "Practice the clutch", true, () -> {
                clutchPractice = true;
                show(Screen.AIR);
            });
        } else {
            action(content, "Connect to practice", true, () -> show(Screen.DEVICES));
        }
    }

    private boolean isCalibrationScreen() {
        return screen == Screen.TUNING || screen == Screen.AIR_SETUP;
    }

    private void addCalibrationAction(LinearLayout content) {
        action(content, "Calibrate gyroscope", false, this::beginCalibration);
        mono.space(content, 8);
        calibrationStatus = mono.label(calibrationMessage == null ? "Set the phone on a stable surface." : calibrationMessage, 14, false);
        calibrationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(calibrationStatus);
    }

    private void beginCalibration() {
        if (calibration != null) return;
        int generation = ++calibrationGeneration;
        calibration = AirMouseSensors.calibrate(sensors, values -> ui.post(() -> {
            if (calibrationGeneration != generation || !isCalibrationScreen() || !foreground) return;
            preferences.edit().putFloat("gyroX", (float) values[0]).putFloat("gyroY", (float) values[1])
                    .putFloat("gyroZ", (float) values[2]).apply();
            cancelCalibration();
            calibrationFeedback("Calibration saved.");
        }));
        calibrationFeedback(calibration == null ? "Gyroscope sampling is unavailable." : "Calibrating. Keep the phone still.");
        if (calibration != null) ui.postDelayed(() -> {
            if (calibrationGeneration != generation) return;
            cancelCalibration();
            calibrationFeedback("Could not get a steady sample. Set the phone down and try again.");
        }, 6000);
    }

    private void cancelCalibration() {
        if (calibration == null) return;
        calibration.close();
        calibration = null;
        calibrationGeneration++;
        calibrationFeedback("Calibration stopped.");
    }

    private void calibrationFeedback(String message) {
        calibrationMessage = message;
        if (calibrationStatus != null) calibrationStatus.setText(message);
    }

    private void appearance(LinearLayout content) {
        heading(content, "Appearance");
        for (String option : new String[]{"System", "Dark", "Light"}) {
            boolean selected = preferences.getString("appearance", "System").equals(option);
            action(content, selected ? option + " · Selected" : option, selected, () -> {
                preferences.edit().putString("appearance", option).apply();
                render();
            });
        }
    }

    private void guide(LinearLayout content) {
        heading(content, "Gesture guide");
        detail(content, "Air mouse", "Hold the center pad to engage motion. Lift to reposition your phone. Drag the scroll rail to scroll vertically.");
        detail(content, "Clicking", "Double-tap the Air or Touchpad surface for one left-click. Tap Touchpad with two fingers for a right-click.");
        detail(content, "Touchpad", "Slide one finger to move the pointer and two fingers in the same direction to scroll.");
        detail(content, "Dragging", "On Touchpad, double-tap and slide without lifting the second tap. You can also hold Left click while moving the pad or aiming.");
        detail(content, "More gestures", "With the updated Windows receiver, pinch to zoom or swipe with three fingers to switch apps.");
    }

    private void diagnostics(LinearLayout content) {
        heading(content, "Diagnostics");
        diagnosticsLabel = mono.label(timing == null ? "Waiting for round-trip samples" : timing, 20, true);
        content.addView(diagnosticsLabel);
        mono.space(content, 16);
        content.addView(mono.label("Round-trip measurements cover the Wi-Fi link and receiver response. Cursor and display latency require a separate measurement.", 15, false));
        if (receiver != null) {
            mono.space(content, 20);
            content.addView(mono.label("Receiver  " + receiver, 15, true));
        }
    }

    private void about(LinearLayout content) {
        heading(content, "About air.");
        detail(content, "Windows connection", "Keep both devices on the same Wi-Fi. If pairing times out, open Pair a phone on Windows for a fresh code.");
        detail(content, "Air mouse requirements", "Air mouse uses a gyroscope and gravity sensor. Touchpad works on phones without these sensors.");
        detail(content, "Safety", "Pausing, leaving a control screen, and backgrounding the app release held input.");
    }

    private void heading(LinearLayout content, String label) {
        mono.space(content, 24);
        TextView title = mono.label(label, 32, true);
        title.setLetterSpacing(-0.035f);
        title.setAccessibilityHeading(true);
        content.addView(title);
        mono.space(content, 20);
    }

    private void detail(LinearLayout content, String title, String body) {
        content.addView(mono.label(title, 18, true));
        mono.space(content, 8);
        content.addView(mono.label(body, 15, false));
        mono.space(content, 24);
    }

    private void action(LinearLayout content, String title, boolean prominent, Runnable callback) {
        mono.space(content, 8);
        content.addView(mono.button(title, prominent, callback), new LinearLayout.LayoutParams(-1, -2));
    }

    private void setting(LinearLayout content, String title, String description, Runnable callback) {
        action(content, title, false, callback);
        mono.space(content, 4);
        content.addView(mono.label(description, 13, false));
        mono.space(content, 12);
    }

    private void toggle(LinearLayout content, String label, String description, String key, boolean defaultValue) {
        Switch toggle = new Switch(this);
        toggle.setText(label);
        toggle.setTextColor(mono.text);
        toggle.setMinHeight(mono.dp(Mono.TARGET));
        toggle.setChecked(preferences.getBoolean(key, defaultValue));
        toggle.setThumbTintList(ColorStateList.valueOf(mono.text));
        toggle.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked}, new int[0]},
                new int[]{mono.muted, mono.line}));
        toggle.setOnCheckedChangeListener((view, checked) -> preferences.edit().putBoolean(key, checked).apply());
        content.addView(toggle);
        content.addView(mono.label(description, 13, false));
        mono.space(content, 12);
    }

    private void connect(String value, EditText field) {
        Wire wire;
        try {
            wire = new Wire(value);
        } catch (IllegalArgumentException error) {
            if (field != null) field.setError("Enter the complete pairing code from Windows.");
            else {
                feedback = "This pairing code is invalid. Open a fresh QR code on Windows.";
                render();
            }
            return;
        } catch (GeneralSecurityException error) {
            feedback = "Encrypted Wi-Fi is unavailable on this phone.";
            link = Link.FAILED;
            render();
            return;
        }
        if (field != null) {
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(field.getWindowToken(), 0);
            field.setText("");
        }
        receiver = wire.address.getHostString();
        feedback = "Waiting for the Windows receiver…";
        link = Link.CONNECTING;
        paused = false;
        desktopPaused = false;
        keyboardReady = false;
        Transport.Listener listener = new Transport.Listener() {
            @Override public void receiverState(boolean inputPaused, boolean keys) {
                ui.post(() -> {
                    if (transport == null || transport.listener() != this
                            || (desktopPaused == inputPaused && keyboardReady == keys)) return;
                    if (inputPaused) releaseControls();
                    desktopPaused = inputPaused;
                    keyboardReady = keys;
                    if (link == Link.CONNECTED && hasNavigation()) {
                        syncInput();
                        render();
                    }
                });
            }
            @Override public void commandRejected() {
                ui.post(() -> {
                    if (transport != null && transport.listener() == this && keyboardPanel != null) {
                        keyboardPanel.commandRejected();
                    }
                });
            }
            @Override public void status(boolean ready, String message) {
                ui.post(() -> onConnectionStatus(this, ready, message));
            }
            @Override public void ended() {
                ui.post(() -> {
                    if (transport != null && transport.listener() == this) {
                        disconnect("Connection ended. Get a new pairing code from Windows.");
                    }
                });
            }
        };
        Transport active = new Transport(wire, listener);
        transport = active;
        active.setForeground(foreground);
        syncInput();
        render();
        ui.postDelayed(() -> {
            if (transport == active && link == Link.CONNECTING) {
                disconnect("Windows did not respond. Check the Wi-Fi network and try a fresh pairing code.");
            }
        }, CONNECT_TIMEOUT_MS);
        new Thread(() -> {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
            } catch (SecurityException restricted) {
                // Input can run at normal priority on restricted devices.
            }
            active.run();
        }, "air-udp").start();
    }

    private void onConnectionStatus(Transport.Listener source, boolean ready, String message) {
        if (transport == null || transport.listener() != source) return;
        if (ready) {
            timing = message;
            if (link == Link.CONNECTING) {
                link = Link.CONNECTED;
                feedback = null;
                preferences.edit().putString("lastReceiver", receiver).apply();
                show(lastControl());
            } else if (link == Link.RECONNECTING) {
                link = Link.CONNECTED;
                feedback = null;
                syncInput();
                render();
            }
        } else if (link == Link.CONNECTED) {
            releaseControls();
            link = Link.RECONNECTING;
            timing = null;
            feedback = "Reconnecting to the Windows receiver…";
            syncInput();
            render();
        }
        if (statusLabel != null) statusLabel.setText(connectionLabel());
        if (latencyLabel != null) latencyLabel.setText(linkTiming());
        if (diagnosticsLabel != null && timing != null) diagnosticsLabel.setText(timing);
    }

    private void disconnect(String message) {
        releaseControls();
        if (transport != null) transport.close();
        transport = null;
        receiver = null;
        timing = null;
        desktopPaused = false;
        keyboardReady = false;
        link = message == null ? Link.IDLE : Link.FAILED;
        feedback = message;
        screen = Screen.DEVICES;
        syncInput();
        render();
    }

    private void syncInput() {
        if (foreground && transport != null && wifi == null) {
            WifiManager manager = getApplicationContext().getSystemService(WifiManager.class);
            if (manager != null) {
                wifi = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "air:input");
                wifi.acquire();
            }
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else if (!foreground || transport == null) {
            if (wifi != null) wifi.release();
            wifi = null;
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        if (inputReady() && screen == Screen.AIR && airAvailable) {
            if (air == null) {
                air = AirMouseSensors.start(sensors, transport::pointer, sensitivity() / 100.0, alwaysOn(),
                        new double[]{preferences.getFloat("gyroX", 0), preferences.getFloat("gyroY", 0),
                                preferences.getFloat("gyroZ", 0)});
                if (air == null) airAvailable = false;
            }
        } else if (air != null) {
            air.close();
            air = null;
        }
        boolean observe = !clutchPractice && airAvailable && inputReady() && (screen == Screen.AIR || screen == Screen.PAD)
                && preferences.getBoolean("posture", false);
        if (observe && !postureListening) {
            postureListening = sensors.registerListener(postureListener, sensors.getDefaultSensor(Sensor.TYPE_GRAVITY), 100_000);
        } else if (!observe && postureListening) {
            sensors.unregisterListener(postureListener);
            postureListening = false;
            posture.reset();
        }
    }

    private boolean inputReady() {
        return foreground && link == Link.CONNECTED && transport != null && !paused && !desktopPaused;
    }

    private boolean leftHanded() { return preferences.getBoolean("leftHanded", false); }
    private boolean alwaysOn() { return !clutchPractice && preferences.getBoolean("alwaysOn", false); }
    private int sensitivity() { return preferences.getInt("sensitivity", 100); }
    private float density() { return getResources().getDisplayMetrics().density; }

    private void releaseControls() {
        releaseControls(false);
    }

    private void releaseControls(boolean finishKeys) {
        finishTap();
        airTaps.cancel();
        gestures.cancel();
        pointers = 0;
        mouseHeld = 0;
        clutch = false;
        if (air != null) air.motion.setEngaged(false, SystemClock.elapsedRealtimeNanos());
        if (transport != null) {
            transport.button(3, false);
            if (finishKeys) transport.finishKeys();
            else transport.releaseKeys();
        }
    }

    private boolean clutchTouch(View view, MotionEvent event) {
        if (air == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                view.requestUnbufferedDispatch(event);
                clutchX = event.getX() / density();
                clutchY = event.getY() / density();
                airTaps.begin(event.getEventTime(), clutchX, clutchY);
                setClutch(true, eventTime(event));
                haptic(view, HapticFeedbackConstants.CLOCK_TICK);
            }
            case MotionEvent.ACTION_MOVE -> airTapMotion(event);
            case MotionEvent.ACTION_POINTER_DOWN -> airTaps.added(event.getPointerCount());
            case MotionEvent.ACTION_UP -> {
                airTapMotion(event);
                airTaps.end(event.getEventTime());
                setClutch(false, eventTime(event));
            }
            case MotionEvent.ACTION_CANCEL -> {
                airTaps.cancel();
                setClutch(false, eventTime(event));
            }
            default -> { }
        }
        return true;
    }

    private void airTapMotion(MotionEvent event) {
        float x = event.getX() / density();
        float y = event.getY() / density();
        airTaps.motion(x - clutchX, y - clutchY);
        clutchX = x;
        clutchY = y;
    }

    private void setClutch(boolean pressed, long time) {
        if (air == null || clutch == pressed) return;
        clutch = pressed;
        air.motion.setEngaged(pressed, time);
        refreshClutch();
    }

    private Button mouseButton(int mask) {
        Button view = mono.button(mask == 1 ? "Left click" : "Right click", false, () -> pulse(mask));
        view.setBackground(mono.flatAction());
        view.setEnabled(inputReady() && (screen != Screen.AIR || airAvailable));
        view.setAlpha(view.isEnabled() ? 1f : 0.45f);
        view.setOnTouchListener((button, event) -> {
            if (!inputReady()) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    finishTap();
                    button.setPressed(true);
                    mouseHeld |= mask;
                    haptic(button, HapticFeedbackConstants.VIRTUAL_KEY);
                    mouse(mask, true, eventTime(event));
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    button.setPressed(false);
                    mouseHeld &= ~mask;
                    mouse(mask, false, eventTime(event));
                }
                default -> { }
            }
            return true;
        });
        return view;
    }

    private void pulse(int mask) {
        if (!inputReady() || (mouseHeld & mask) != 0) return;
        finishTap();
        pendingTap = mask;
        mouse(mask, true, SystemClock.elapsedRealtimeNanos());
        haptic(getWindow().getDecorView(), HapticFeedbackConstants.VIRTUAL_KEY);
        endTap = this::finishTap;
        ui.postDelayed(endTap, 75);
    }

    private void finishTap() {
        if (endTap != null) ui.removeCallbacks(endTap);
        endTap = null;
        if (pendingTap != 0) {
            if (transport != null) transport.button(pendingTap, false);
            pendingTap = 0;
        }
    }

    private void mouse(int mask, boolean down, long time) {
        if (air != null) air.motion.button(mask, down, time);
        else transport.button(mask, down);
    }

    private void haptic(View view, int effect) {
        if (preferences.getBoolean("haptics", true)) view.performHapticFeedback(effect);
    }

    private boolean padTouch(View pad, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                pointers = 0;
                twoFinger.reset();
                swipeTravel = 0;
                switchedApps = false;
                pad.requestUnbufferedDispatch(event);
                gestures.begin(event.getEventTime(), event.getX() / density(), event.getY() / density());
                position(event, -1, -1);
            }
            case MotionEvent.ACTION_POINTER_DOWN -> {
                gestures.added(event.getPointerCount());
                position(event, -1, -1);
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                position(event, -1, -1);
                position(event, -1, event.getActionIndex());
            }
            case MotionEvent.ACTION_MOVE -> {
                for (int i = 0; i < event.getHistorySize(); i++) position(event, i, -1);
                position(event, -1, -1);
            }
            case MotionEvent.ACTION_UP -> {
                position(event, -1, -1);
                gestures.end(event.getEventTime());
                pointers = 0;
            }
            case MotionEvent.ACTION_CANCEL -> {
                gestures.cancel();
                finishTap();
                pointers = 0;
            }
            default -> { }
        }
        return true;
    }

    private void position(MotionEvent event, int history, int skip) {
        int count = event.getPointerCount() - (skip < 0 ? 0 : 1);
        if (count == 0) return;
        float x = 0;
        float y = 0;
        float firstX = 0;
        float firstY = 0;
        float span = 0;
        int included = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i != skip) {
                float px = history < 0 ? event.getX(i) : event.getHistoricalX(i, history);
                float py = history < 0 ? event.getY(i) : event.getHistoricalY(i, history);
                if (count == 2) {
                    if (included == 0) {
                        firstX = px;
                        firstY = py;
                    } else {
                        span = (float) Math.hypot(px - firstX, py - firstY) / density();
                    }
                }
                x += px;
                y += py;
                included++;
            }
        }
        float scale = count * density();
        x /= scale;
        y /= scale;
        if (count == pointers) {
            float dx = x - lastX;
            float dy = y - lastY;
            boolean moved = gestures.motion(dx, dy);
            if (count == 1 && moved && gestures.maximumFingers() == 1) {
                transport.move(0, 1.5f * dx, 1.5f * dy);
            } else if (count == 2 && gestures.maximumFingers() == 2) {
                if (twoFinger.move(dx, dy, span - lastSpan, keyboardReady)) gestures.disqualifyTap();
            } else if (count == 3 && keyboardReady && !switchedApps) {
                swipeTravel += dx;
                if (Math.abs(swipeTravel) >= 52) {
                    switchedApps = transport.keyCommand(KeyCommands.CHORD,
                            (byte) (swipeTravel < 0 ? 6 : 2), (byte) 0x09, (byte) 0);
                }
            }
        }
        lastX = x;
        lastY = y;
        lastSpan = span;
        pointers = count;
    }

    private static long eventTime(MotionEvent event) {
        long ageMillis = SystemClock.uptimeMillis() - event.getEventTime();
        return SystemClock.elapsedRealtimeNanos() - ageMillis * 1_000_000L;
    }
}
