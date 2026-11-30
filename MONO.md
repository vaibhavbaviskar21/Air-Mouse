# MONO implementation

## Repository and implementation plan

The Android app uses Android SDK views in `MainActivity`. `AirMouseSensors` and `AirMouseMotion` filter gyro samples independently of rendering, and `Transport` sends authenticated cumulative pointer state using `Wire`. The Windows Rust agent receives that state and injects pointer events via `input`. The existing protocol pairs one phone using a short-lived process key and supports pointer motion, wheel motion, two mouse buttons, and round-trip probes.

| Phase | Shipped or verified |
| --- | --- |
| 0 · Wi-Fi prototype | Android touchpad, authenticated UDP, Rust console receiver, RTT, and loopback checks. |
| 1 · Motion engine | Gyroscope aiming, tilt compensation, clutch, tuning, and click stabilization. Simulated motion checks passed. |
| 2 · Android MONO | Native screens and settings, QR and manual pairing, discovery, touch and gesture handling, and acknowledged keyboard commands. SDK-built APK and Java interaction checks passed. |
| 3 · Windows MONO | Win32 companion and tray, pairing and revocation, pause, diagnostics, and both themes. Build, window smoke checks, and Java–Rust loopback passed. |

The written MONO spec guided the initial implementation while design access was unavailable. Android `0.3.2` uses the retrieved Figma Air, Touchpad, and Keyboard frames for the icon navigation, reticle, and layout. It includes a system splash screen and uses the phone's installed keyboard for live text. [Current implementation](PROJECT_IMPLEMENTATION.md#live-keyboard-and-visual-reference)

## Next phase · Physical validation and input reliability

Run the [physical-device baseline](DEVICE_VALIDATION.md) on two or three phones where available. Establish an unchanged baseline before comparing input-path changes. Build hygiene and loopback investigation can proceed alongside hardware provisioning.

1. **Reduce motion dispatch delay.** The `0.3.1` sender wakes on a changed snapshot and copies cumulative state under a short lock, then encrypts and sends outside it. The same worker still owns packet sequences and cipher state. Timers cover idle snapshots, probes, and socket backpressure. Windows requests above-normal priority on its receive thread. The physical baseline confirmed that Android held `WIFI_MODE_FULL_LOW_LATENCY`. Compare the updated builds on the same phone and network and expand to other phones before attributing latency to one component. [Android Wi-Fi lock behavior](https://developer.android.com/reference/android/net/wifi/WifiManager#WIFI_MODE_FULL_LOW_LATENCY)
2. **Measure the dispatch path.** Add a backward-compatible 54-byte v2 motion packet carrying a 32-bit sensor-event timestamp in microseconds. Define wrap handling and a monotonic time base. Extend probes with receiver timestamps so a four-timestamp exchange can estimate cross-device offset and network delay. Select low-RTT exchanges and account for drift. Report sensor-to-`SendInput` p50 and p99 as estimates. Keep physical motion-to-visible-response as a separate measurement.
3. **Improve wheel and click reliability and remove Windows pointer acceleration.** The updated receiver emits complete Windows wheel detents and carries sub-detent motion across snapshots. Define reliable left and right press transitions and compare packed counters and immediate redundant snapshots. Test packet loss, reordering, counter wrap, drag, and release. Use tracked absolute coordinates with Windows virtual-desktop mapping and verify behavior at multiple scales and monitor layouts. The companion already enables per-monitor DPI awareness. Check input-coordinate mapping separately from window capture.
4. **Reconnect after endpoint or process changes.** Use an authenticated client and server challenge with fresh random values, transcript binding, and HKDF-derived session keys. Accept a changed endpoint only after proof of the durable pairing key. Protect the Windows secret with DPAPI and protect Android key storage with Android Keystore. Use DNS-SD to locate the paired PC. Resolve a private listening address at startup and retain an explicit address as a diagnostic override so DHCP changes do not break auto-start.
5. **Reduce paste round trips.** Add bounded larger text commands and an ordered in-flight window. The receiver currently stores a command watermark and the latest result, so it will need explicit buffering and acknowledgment behavior for retries and out-of-order arrivals before enabling multiple in-flight commands. Keep key transitions small. Measure paste size and duration, and test Unicode ordering, overflow, reconnect, and release.

Bluetooth HID and the signed installer follow the physical baseline and these reliability changes.

## Implemented surfaces

- Android includes onboarding, nearby computers, QR and manual code pairing, device and connection states, Air, Touchpad, Keyboard, shortcuts, media and presentation, settings, calibration, diagnostics and troubleshooting. `Mono` supplies reusable controls, typography, palette, spacing and surfaces. The Android activity retains the current connection through brief backgrounding and remembers the last control screen.
- Windows includes Overview, Pair a phone, Devices, Diagnostics, Preferences and the tray menu. Existing console startup is still supported. The tray uses the real receiver state and can pause input, rotate pairing credentials or revoke the current phone. Closing the window can keep the receiver in the tray. The startup toggle writes the configured companion command to the current user's Windows startup registry key.
- The pointer paths use the existing gyro, cumulative counters, ChaCha20-Poly1305 packet codec and `SendInput` backend. Keyboard actions use authenticated acknowledgments and release held keys on pause, revocation or receiver timeout. UI statistics update with round-trip probes, about once a second.

## Validation

Build the native agent and run the window smoke test on Windows.

```powershell
cargo build --locked --manifest-path agent/Cargo.toml
& agent/tests/companion-smoke.ps1 -Receiver agent/target/debug/jadoo-agent.exe
```

Run the Java-side state checks and authenticated Windows loopback tests with JDK 17 or later.

```powershell
& android/tests/run.ps1 -Receiver agent/target/debug/jadoo-agent.exe
```

The [GitHub Actions workflow](.github/workflows/validation.yml) builds the debug APK with Gradle, builds the receiver with the Windows MSVC toolchain, and runs the same test script. It requires a GitHub repository checkout to record a hosted run.

Device acceptance includes QR scanning, DNS-SD discovery on home Wi-Fi, switching modes or losing connectivity while touching controls, actual Unicode input in Windows apps, Android light and dark layouts at narrow display widths, TalkBack and large font sizes, and physical motion response. Visual comparison with the Figma frames requires design access. Bluetooth HID and durable multi-device credentials need separate transport and key-storage work.
