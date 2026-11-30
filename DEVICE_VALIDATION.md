# Physical device baseline

Use the existing Android `0.3.0` build and MONO Windows companion before changing input scheduling, packet format, or Windows injection. Use two or three Android phones where available. Record one row per phone, Android version, and Wi-Fi setup so later changes can be compared under the same conditions.

## Set up

1. Start the Windows companion on the PC's private Wi-Fi IPv4 address. Install the baseline APK and pair on the same private Wi-Fi. USB debugging can install the app and collect diagnostics. Pointer and keyboard traffic still use Wi-Fi. See the [README](README.md#run-the-prototype).
2. Record the APK version and receiver build, Android version and phone model, Wi-Fi band and access point placement, whether the PC uses Wi-Fi or Ethernet, and Windows display refresh and scale. Treat the pairing QR and code as credentials and keep them out of evidence.
3. Open **Diagnostics** on both platforms. Wait for a representative set of RTT samples. Record sample count, p50, p99, and the Windows sequence-gap estimate. Use a separate note for visible cursor behavior.

## Exercise each device

| Area | Procedure and evidence |
| --- | --- |
| First pair | Try discovery, QR scan, and manual code. Record any prompt, timeout, or unsupported state and the exact step where it appears. Use a fresh code for an independent attempt. |
| Air and touchpad | Aim slowly and quickly, draw a straight line on the touchpad, scroll in both directions, and drag across a harmless local test surface. Record jitter, dead zones, lag, missed gestures, and whether performance changes after several minutes. |
| Idle and Wi-Fi power behavior | With a control screen visible, alternate several minutes of idle and short motion bursts. Repeat after screen off and on, and compare first-motion response and sustained motion. If debug tooling exposes lock state, record it together with the foreground and screen state. |
| Clicks and Windows scaling | Use a scratch window with two harmless click targets. Check left and right clicks, drag start and finish, and repeated clicks. Repeat on different monitors and at 100% and 125% or the available display scale. Record Windows pointer acceleration settings. |
| Background and reconnect | Background and resume the app, interrupt Wi-Fi while a button is held, and then restart the app. Record whether input releases and whether the same session restores. Restarting the process or changing the endpoint can require generating a fresh code in this baseline. |
| Text and keys | Focus a local scratch editor. Send ASCII, multibyte text, emoji and newlines. Try a large paste up to the current 512 UTF-16 code-unit limit and record delivery time and character count. Check that held or sticky modifiers release after pause or disconnect. |
| Physical response | With a high-frame-rate camera, frame both the finger or phone motion and the PC display. Record the frame rate and frame counts for repeated actions. Report motion-to-visible-response separately from UDP RTT. Camera footage includes display and scanout delay, so it does not establish sensor-to-injection timing. |

## Results

| Build and device | Wi-Fi and display setup | RTT p50 / p99 and sample count | Observations and evidence | Status |
| --- | --- | --- | --- | --- |
| Android `0.3.0` SDK-built APK on V2437, Android 16 (API 36), MONO receiver in console mode | 2.4 GHz Wi-Fi, 60 Hz Windows display | 11.1 ms p50 / 33.7 ms p99, 120 samples | The receiver authenticated the phone and Android showed **Connected** and a held `air:input` Wi-Fi lock of type 4. A scripted horizontal Touchpad swipe moved the Windows cursor 64 pixels in the expected direction with no vertical change. USB was used to automate the swipe. Input traveled over Wi-Fi. The user confirmed both Touchpad and Air moved the cursor, reported lag and slow or absent scrolling, and requested calibration and aiming guidance. | Pairing and pointer motion passed. The reported feel and scrolling issues motivated the `0.3.1` follow-up. Optical latency, additional devices, and an extended session remain pending. |
| Android `0.3.1` and updated Windows receiver | Same setup as the baseline | Pending | The signed update installed over the baseline on the V2437. The updated receiver bound to the same private Wi-Fi endpoint and logged a successful phone authentication, but Android displayed a connection timeout. Updated sender and receiver exchanged authenticated RTT on localhost. | Physical pairing, wheel behavior, Learn Air, and timing comparison are pending. |

Record observed values and failures here. Use a separate row for every device and materially different network condition. If hardware or a measurement method is unavailable, record the limitation and keep the result pending.
