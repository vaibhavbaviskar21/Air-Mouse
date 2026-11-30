# air. project implementation

Updated 30 November 2026. The workspace and Rust package use the internal name Jadoo. The Android app and installed Windows companion use the product name **air.**

## Problem and scope

Use an Android phone as a wireless mouse and keyboard for a Windows PC on the same private network. The phone supports both aiming in the air and operating a touchpad on the screen. The Windows companion should be easy to pair from the phone and safe to leave running in the tray.

Android `0.3.2` includes Air, Touchpad, live Keyboard, a branded launch screen, device selection, discovery, QR and manual pairing, settings, diagnostics, and Learn Air. The Windows `0.3.1` companion exposes Overview, Pair a phone, Devices, Diagnostics, and Preferences, plus a tray menu. It accepts one phone session at a time and is packaged in a per-user x64 test installer. Bluetooth HID, durable multi-device pairing, and release code signing remain pending.

## Architecture

```mermaid
flowchart LR
    subgraph Android
        UI[MainActivity and MONO controls]
        Sensors[Gyroscope and gravity sensors]
        Filter[AirMouseMotion]
        Gestures[Air taps, Touchpad gestures and scroll rail]
        IME[Native Android keyboard]
        Keys[LiveEditor and KeyCommands]
        Tx[Transport and Wire]
        QR[QR scanner or manual code]
        NSD[Android network service discovery]
        Sensors --> Filter --> Tx
        UI --> Gestures --> Tx
        UI --> Keys --> Tx
        IME --> Keys
        UI --> QR --> Tx
        NSD --> UI
    end
    subgraph Windows
        Rx[Rust receiver and packet decoder]
        Pointer[Pointer totals and button state]
        Keyboard[Key command decoder and held keys]
        Input[Win32 SendInput]
        Tray[Win32 companion and tray]
        DNS[WinDNS service advertisement]
        Rx --> Pointer --> Input
        Rx --> Keyboard --> Input
        Rx -->|Status snapshots| Tray
        Tray -->|Pause, revoke, exit| Rx
        Rx --> DNS
    end
    Tx <-->|Authenticated UDP on private Wi-Fi| Rx
    Tray -->|Pairing code or QR| QR
    DNS -->|DNS-SD service metadata| NSD
```

The Windows GUI and receiver run in the same process, with the UDP receive loop on a worker thread when launched in tray mode. Android runs gyro sampling on a sensor thread and UDP on a separate worker. The UI dispatches discrete commands and reads connection state without rendering each motion sample.

Windows applies input directly on the receive path with `SendInput` and requests above-normal priority for the receive thread. Android acquires `WIFI_MODE_FULL_LOW_LATENCY` when a transport is active in the foreground and releases it in the background or when the transport closes. The Wi-Fi lock's effect depends on the device, association, and screen state. [Windows receive loop](agent/src/main.rs) · [Android session lifecycle](android/app/src/main/java/org/jadoo/airmouse/MainActivity.java) · [Android Wi-Fi lock documentation](https://developer.android.com/reference/android/net/wifi/WifiManager#WIFI_MODE_FULL_LOW_LATENCY)

## Repository map and dependencies

| Area | Responsibility and entry points |
| --- | --- |
| Android application | Native Java 17 views and input lifecycle in `MainActivity`. `Mono` defines shared visual tokens and renders the Figma icons and reticle as native vector drawables. Android's splash API supplies the launch screen on API 31 and newer, with a launch window background on API 29 and 30. `KeyboardPanel` hosts `LiveEditor` and the special keys. [Android entry point](android/app/src/main/java/org/jadoo/airmouse/MainActivity.java) · [MONO views](android/app/src/main/java/org/jadoo/airmouse/Mono.java) · [Resources](android/app/src/main/res) · [Live editor](android/app/src/main/java/org/jadoo/airmouse/LiveEditor.java) |
| Motion and gestures | `AirMouseSensors` integrates Android sensors. `AirMouseMotion` handles tilt, filtering, gain, clutch, and click stabilization. `MotionCalibration`, `Posture`, and `TouchpadGestures` keep state and decisions separate from the UI. [Sensor adapter](android/app/src/main/java/org/jadoo/airmouse/AirMouseSensors.java) · [Motion engine](android/app/src/main/java/org/jadoo/airmouse/AirMouseMotion.java) · [Gesture state](android/app/src/main/java/org/jadoo/airmouse/TouchpadGestures.java) |
| Android pairing | `NearbyComputers` browses DNS-SD using `NsdManager`. `QrScanner` uses the camera and ZXing Core 3.5.3. Camera access is optional because manual pairing is available. [Discovery](android/app/src/main/java/org/jadoo/airmouse/NearbyComputers.java) · [QR scanner](android/app/src/main/java/org/jadoo/airmouse/QrScanner.java) |
| Android network | `Transport` schedules snapshots, probes, reports, and commands using a nonblocking datagram channel. `Wire` encodes and authenticates packets. `KeyCommands` owns the bounded queue and acknowledgment state. [Transport](android/app/src/main/java/org/jadoo/airmouse/Transport.java) · [Codec](android/app/src/main/java/org/jadoo/airmouse/Wire.java) · [Command queue](android/app/src/main/java/org/jadoo/airmouse/KeyCommands.java) |
| Windows receiver | Rust 2021 with `windows-sys`, `chacha20poly1305`, `rand`, and `base64`. `main.rs` owns socket binding, pairing, timeout and pause handling. `wire.rs` validates datagrams. Pointer and keyboard injection live in `input.rs` and `keyboard.rs`. [Receiver](agent/src/main.rs) · [Windows codec](agent/src/wire.rs) · [Pointer injection](agent/src/input.rs) · [Keyboard injection](agent/src/keyboard.rs) |
| Windows companion | Native Win32 windows and tray, GDI painting, QR generation using `qrcode`, per-user preferences, and optional startup registration. `discovery.rs` advertises the service via WinDNS. [Companion](agent/src/companion.rs) · [DNS-SD registration](agent/src/discovery.rs) |
| Windows packaging | Inno Setup 7 installs the `windows-gui` build as `air.exe` under the current user's `%LOCALAPPDATA%\Programs\air`, creates a Start menu shortcut and registers an uninstaller. The package shares the Rust source with the console build. [Installer source](agent/installer/air.iss) · [Build script](agent/installer/build.ps1) |
| Build and validation | Android Gradle Plugin 8.11.1 with SDK 36 and minimum API 29. Cargo locks the Rust dependencies. Local builds, signing material, and disposable test outputs live under the ignored `.tools/` directory. [Android build](android/app/build.gradle) · [Android permissions](android/app/src/main/AndroidManifest.xml) · [Cargo manifest](agent/Cargo.toml) · [Validation commands](MONO.md#validation) |
| Project site | Static HTML and CSS in `docs/`. The README and site share the images in `docs/assets/`. The Android images are supplied Figma design previews. The Windows image captures the companion in an unpaired test session. [Landing page source](docs/index.html) · [README](README.md) |

## Pairing and session lifecycle

1. Start the receiver on a private IPv4 address and UDP port. The GUI and Android discovery use `_airmouse._udp` DNS-SD records to make nearby companions visible. Discovery metadata carries the desktop name and service information. The pairing code comes from the desktop window or console.
2. The companion generates a fresh random 32-byte key. It represents the IPv4 address, little-endian port, and key as a one-time base64url code. The desktop QR wraps the same code with the `air:` prefix. Manual entry and scanning both call the same Android connection path.
3. The phone creates a random session salt and sends authenticated packets. The first valid packet pins its source endpoint and salt. The authenticated pong confirms connectivity and announces pause and keyboard capability. Android opens the last-used control mode after the initial connection succeeds.
4. Android releases held controls when leaving a control screen or backgrounding. While the process stays alive, it keeps the session with less frequent background traffic. Android waits about seven seconds for initial pairing and about three seconds without a valid pong before showing reconnecting. Windows starts releasing held input after approximately 500 ms without valid pointer snapshots and marks the phone offline after about three seconds.
5. The receiver stays pinned to the original source and salt after an offline timeout. Choose **Generate fresh code** or revoke the old phone to clear the pin and rotate the key. A receiver restart also rotates the key. Android remembers the last computer address for reference and stores preferences and calibration, while the pairing key belongs to the live connection.

```mermaid
sequenceDiagram
    participant U as User
    participant W as Windows companion
    participant A as Android app
    W->>W: Generate session key and pairing code
    U->>A: Scan QR or enter pairing code
    A->>W: Authenticated ping and pointer snapshot
    W->>W: Pin phone endpoint and session salt
    W-->>A: Authenticated pong with capabilities
    A->>W: Cumulative pointer snapshots
    A->>W: Key command with command identifier
    W-->>A: Authenticated command acknowledgment
    Note over W,A: Pointer updates continue while a key command awaits acknowledgment
    U->>W: Revoke phone or generate fresh code
    W->>W: Release input and rotate pairing key
```

Sources for this lifecycle are the Android screen transitions and Windows receiver loop. [Activity](android/app/src/main/java/org/jadoo/airmouse/MainActivity.java) · [Receiver](agent/src/main.rs)

## Input and protocol details

| Path | Current behavior |
| --- | --- |
| Air mouse | The app requests the fastest available gyro rate and 100 Hz gravity samples. It removes gyro bias, projects motion onto tilt-compensated axes, applies a soft dead zone and a 1 € filter, and scales the result. Releasing the clutch stops aiming. Always on bypasses the clutch. A click can reverse up to 60 ms of recent gyro motion and freeze motion for 100 ms. The scroll rail sends separate vertical scroll input. [Motion engine](android/app/src/main/java/org/jadoo/airmouse/AirMouseMotion.java) · [Sensor registration](android/app/src/main/java/org/jadoo/airmouse/AirMouseSensors.java) |
| Surface clicks and Touchpad | Double-tap Air or Touchpad for one left-click. The dedicated buttons accept direct presses. In Touchpad, a single finger moves the cursor, two moving together scroll, and a two-finger tap right-clicks. Moving on the second tap starts a drag. Pinch-to-zoom and three-finger app switching use commands when the receiver advertises keyboard capability. Scroll sends the accumulated onset movement and uses 2× gain, so 9 dp of parallel motion produces one 120-unit wheel detent at the Windows receiver. [Gesture state](android/app/src/main/java/org/jadoo/airmouse/TouchpadGestures.java) · [Event handling](android/app/src/main/java/org/jadoo/airmouse/MainActivity.java) · [Wheel conversion](agent/src/input.rs) |
| Pointer snapshots | UDP packet types 1 and 2 carry cumulative X, Y, horizontal and vertical scroll totals and button state. Each total uses 1/256 units. The receiver derives deltas with wrapping subtraction and rebases after idle or pause. Changed motion and buttons wake the sender to take the newest snapshot. Encryption and nonblocking sends happen outside the state lock. Android sends idle foreground snapshots every 50 ms and probes about once a second. A blocked send retries the latest state after 1 ms. [Sender](android/app/src/main/java/org/jadoo/airmouse/Transport.java) · [Pointer state application](agent/src/input.rs) |
| Scroll output | The receiver carries fractional gesture movement across snapshots and emits full signed 120-unit Windows detents. The conversion uses 18 dp per detent and applies in both axes. [Wheel conversion](agent/src/input.rs) · [Windows wheel behavior](https://learn.microsoft.com/en-us/windows/win32/learnwin32/other-mouse-operations) |
| Keyboard and shortcuts | The phone sends key down, key up, release, Unicode text, chords, lock, and zoom. Text is split into chunks of up to six UTF-16 code units while preserving surrogate pairs. Types 5 and 6 carry commands and acknowledgments. The bounded queue has one command in flight, retries at a target interval of 35 ms, and uses a fresh packet sequence with the same command identifier. Windows deduplicates the command and acknowledges its result. [Command queue](android/app/src/main/java/org/jadoo/airmouse/KeyCommands.java) · [Windows command handling](agent/src/keyboard.rs) |

### Live keyboard and visual reference

The Keyboard screen opens the installed Android input method. The editor watches commits and batches, keeps incomplete composition on the phone, and queues committed Unicode edits automatically. Corrections compare the recent local text by code point and queue Backspace chords followed by replacement text as one insertion into the command queue. Normal navigation away from Keyboard appends a release after queued edits. Backgrounding or losing the session follows the existing release and queue-clearing behavior. The protocol is compatible with the Windows `0.3.1` installer. The local editor is transient and assumes Windows remains focused on the same text and caret during a correction. Windows target apps own selection and Unicode deletion behavior, including multi-code-point graphemes. [Live editor](android/app/src/main/java/org/jadoo/airmouse/LiveEditor.java) · [Command queue](android/app/src/main/java/org/jadoo/airmouse/KeyCommands.java)

The Air, Touchpad, and Keyboard Figma frames were retrieved for `0.3.2`. Their header and navigation icons, selected dot, and layered Air reticle are local native drawables. The screens use the supplied dark palette and responsive Android views and retain the light and system options. Android draws its own system bars and live keyboard, with the new double-tap guidance and existing Air training controls adapted into the layouts. [Air reference](https://www.figma.com/design/tP0IWZnuAz2zURrcOsHzEu?node-id=1-104) · [Touchpad reference](https://www.figma.com/design/tP0IWZnuAz2zURrcOsHzEu?node-id=1-170) · [Keyboard reference](https://www.figma.com/design/tP0IWZnuAz2zURrcOsHzEu?node-id=1-200)
| Diagnostics | Type 3 returns a pong. On capable peers, type 4 reports p50 and p99 RTT and sample count. RTT uses up to 120 successful probes and measures network round trip plus receiver response. Estimated packet loss on Windows counts sequence gaps and can include reordering. End-to-end cursor latency requires separate instrumentation. [Timing and reporting](android/app/src/main/java/org/jadoo/airmouse/Transport.java) · [Windows diagnostics](agent/src/companion.rs) |

Each datagram is 50 bytes. The authenticated clear header is 16 bytes, the encrypted body is 18 bytes, and the ChaCha20-Poly1305 tag is 16 bytes. A packet's nonce uses the session salt and sequence, with bit 31 set for replies. The receiver checks the peer, authentication tag, salt, and monotonic sequence before processing input. Pair on a private network and treat the QR and its decoded contents as credentials. The protocol and injection code contain the authoritative wire and behavior details. [Protocol summary](README.md#protocol-and-compatibility) · [Windows codec](agent/src/wire.rs)

## Key decisions and trade-offs

| Decision | Reason and consequence |
| --- | --- |
| Native Android views and Win32 | The prototype already used Java and a Rust console agent. The MONO redesign retained that stack and isolated platform UI from input and transport. This avoided a toolkit migration and kept the console entry point available for automation. |
| Cumulative UDP pointer state | A later delivered snapshot can recover missed movement without holding up new input. A click whose down and up snapshots are both missed can be lost. Windows relative pointer acceleration can also alter movement for different packet groupings. |
| Acknowledged key commands beside pointer snapshots | Keys and text require deduplication and ordering. The command queue waits for its own acknowledgments so it does not make pointer output wait. UTF-16 chunking bounds command packet size. |
| Discovery separate from authorization | Nearby visibility gives the user a way to find companions. The QR or code carries the key out of band. Pinning one phone and rotating the key on re-pairing keeps authorization simple at the cost of fresh pairing after a process restart. |
| Clutch, calibration, and stabilization | Tilt and bias compensation address orientation and drift. A clutch gives the user control over when aim samples move the pointer. Rewind and freeze address shifts around a click. The thresholds still need tuning against physical-device measurements. |
| Background keepalive with independent input release | Retaining the socket allows the same app session to resume after brief backgrounding. Releasing controls independently limits stuck buttons and modifiers when the phone or network stops sending. |

## Run, build, and operate

- Build the receiver with `cargo build --locked --manifest-path agent/Cargo.toml`. The verified local build used the Windows GNU toolchain. The console entry point takes `<private-ip>:<port>`. Add `--tray` for the GUI and `--minimized` to start in the tray. Running without arguments opens the companion, uses the private IPv4 address selected by the PC's default route, and tries UDP ports `43160`–`43169`. The explicit endpoint remains available for adapter selection or diagnostics. [Pairing instructions](README.md#pair-the-apps)
- Build the Windows package using Cargo with `--release --features windows-gui`, and pass its executable to `agent/installer/build.ps1`. The installed executable opens as a Windows GUI from Start. The per-user test installer is unsigned and leaves the network permission decision to Windows Firewall. [Build instructions](README.md#build-the-windows-companion)
- Build Android with `gradle -p android :app:assembleDebug` using Gradle 8.13, JDK 17 or later, and SDK Platform 36. The full Gradle build passed locally and produced `android/app/build/outputs/apk/debug/app-debug.apk`. The earlier SDK-built APK is `.tools/air-android/air-debug.apk`. The verified Windows executable is `.tools/mono-agent-target/debug/jadoo-agent.exe`. These local artifacts are debug builds. [Automated build and test workflow](.github/workflows/validation.yml)
- Use **Pair a phone** on Windows and **Devices** on Android. If discovery fails, use the QR or manual code on the same private Wi-Fi. If Windows Firewall prompts for the executable, allow the private-network profile. Do not put pairing keys in issues, logs intended for sharing, or documentation.
- **Pause input** suppresses injection while the receiver can continue responding to the phone. **Devices** shows the session and can revoke access. **Start with Windows** registers the executable with `--tray --minimized` in the current user's Run key. It selects a route at startup, so the registration does not store the PC's current IP. Companion appearance and close behavior persist under `%LOCALAPPDATA%\air.\preferences.ini`. Use **Exit** from the tray to stop the companion or Ctrl+C in console mode. [Windows operations](agent/src/companion.rs)

### Project site and publishing

Open [docs/index.html](docs/index.html) locally or serve the `docs/` directory using a static file server. GitHub Pages publishes the `/docs` folder from `main`. The `.nojekyll` file tells Pages to copy the static files as written. Relative paths keep images and styles working beneath the `/Air-Mouse/` project URL. The page uses locally hosted Geist and Instrument Serif with [font licenses](docs/assets/fonts) and system fallbacks. It has no application backend.

The public Windows image shows the overview before pairing. Screens that display QR codes, connection keys, or real device details belong in the ignored local test folder. The site shows the input flow in HTML, and the README uses a short Mermaid diagram for GitHub.

### Public app downloads

The first public preview uses GitHub Release `v0.3.2` for the compatible pair of Windows `0.3.1` and Android `0.3.2`. The release tag points to the source used for those builds. The Windows x64 Inno Setup installer is unsigned, and the Android APK uses the debug signature from the prior test builds. The release notes list SHA-256 hashes for both packages. The README and landing page link directly to the versioned release assets. Keep the Windows and Android buttons on the same release when updating them. The installers live in GitHub Releases, with local build artifacts under the ignored `.tools/` directory. [Release and checksums](https://github.com/vaibhavbaviskar21/Air-Mouse/releases/tag/v0.3.2) · [Install and pair](README.md#downloads)

## Problems encountered and resolutions

| Symptom and evidence | Diagnosis, action, and verification |
| --- | --- |
| Android displayed **Waiting for the Windows receiver** after a previous connection. | The process and UDP listener still existed, and the receiver log showed an earlier authenticated phone. The source confirmed that the process retained its endpoint and salt across reconnect attempts. Restarting the old console receiver reset the key and session, and the new listener and code were verified. The MONO companion now exposes rotation and revocation directly. The stale pairing was the likely cause of that specific timeout. |
| The initial Android Gradle attempt used an invalid `JAVA_HOME`. The resumed full Gradle build then reported `Buffer` where the code required `ByteBuffer`. | The first environment pointed at the JDK's `bin` directory. The corrected setting pointed at the JDK root. The earlier direct SDK build had compiled against the JDK's covariant return types, while Android's Gradle compilation resolved the relevant methods to `Buffer`. The fix calls `clear`, `position`, and `limit` on separate statements and uses the original `ByteBuffer` reference. Gradle `:app:assembleDebug` then passed. [Codec](android/app/src/main/java/org/jadoo/airmouse/Wire.java) · [Transport](android/app/src/main/java/org/jadoo/airmouse/Transport.java) |
| A Windows Rust build reported that the DNS bindings were configured out. | A build started before the manifest enabled the Windows DNS feature. Its compilation saw the new module without the corresponding dependency feature. A fresh locked Windows GNU build included `Win32_NetworkManagement_Dns` and completed successfully. |
| A programmatic Windows capture cropped the window at 125% scaling. | The capture process measured virtualized coordinates while `PrintWindow` produced physical pixels. The smoke test now requests per-monitor DPI awareness for the capture and restores its previous context afterward. The resulting dark and light captures were inspected. [Smoke test](agent/tests/companion-smoke.ps1) |
| The installer smoke test initially could not find the launched window. | PowerShell passed an empty title through a managed string parameter, which made the lookup depend on the title. Passing a native null pointer matches the window by class alone. The corrected check found the installed executable's window and opened **Pair a phone**. |
| An intermittent Java–Rust loopback failure occurred before the initial authenticated pong. | Reproduction missed the first pong in 2 of 20 trials at 500 ms, once each on fixed and dynamic ports. A separate 1,500 ms test also timed out. In the missed trials the receiver stayed alive without logging a newly authenticated phone. A temporary receiver tracing arrival, decode, and send passed 80 further trials without a miss, so the failing stage and root cause remain open. The integration test now makes up to three fresh authenticated probes during setup, as the app normally retries discovery of its live session. The negative authentication and replay checks and later command assertions remain strict. [Protocol integration test](android/tests/ProtocolIntegrationTest.java) |
| The design reference could not be inspected during MONO implementation. | The connected Figma design tools were unavailable in that session. The written MONO specification guided the implementation. Exact visual comparison with the Figma frames remains pending. [Design reference](https://www.figma.com/design/tP0IWZnuAz2zURrcOsHzEu) |
| The first physical phone moved the cursor in both modes, but the user reported lag and slow or absent scrolling. | Source inspection confirmed a 5 ms motion send gate and small Windows wheel deltas. The new sender wakes on changed state, keeps encryption and sending outside the snapshot lock, and leaves probes and keepalives on timers. The receiver requests above-normal thread priority and accumulates wheel motion into complete detents. The user also requested help with setup and aiming. **Learn Air** exposes the existing stillness-based calibration and offers live clutch practice that temporarily suspends Always on and posture switching. The exact target application's handling of the original wheel messages was not observed. [Device baseline](DEVICE_VALIDATION.md) · [Sender](android/app/src/main/java/org/jadoo/airmouse/Transport.java) · [Air setup](android/app/src/main/java/org/jadoo/airmouse/MainActivity.java) · [Wheel conversion](agent/src/input.rs) |
| The `0.3.1` receiver authenticated a physical phone after the update, but Android displayed a pairing timeout. | The Windows log recorded authentication, while the Android screen showed **Windows did not respond**. Localhost tests of the updated sender and receiver passed, including authenticated RTT probes. The failing stage on the physical link remains unresolved. Use a fresh code on the next physical retest and capture both ends of the exchange. [Device baseline](DEVICE_VALIDATION.md#results) |
| Touchpad scrolling continued to be reported as absent or ineffective. | The Android handler discarded the motion before a gesture crossed 5 dp, could classify uneven parallel movement as zoom, and sent the remaining distance one-for-one to a receiver awaiting 18 dp per detent. The replacement classifier uses the ratio of net centroid movement to span change to distinguish mostly opposing motion. It locks the decision, sends accumulated travel, and doubles scroll gain. The regression check simulates one finger leading the other and confirms a signed full-detent input. The physical device and foreground Windows app still need a retest. [Gesture implementation](android/app/src/main/java/org/jadoo/airmouse/TouchpadGestures.java) · [Gesture checks](android/tests/MonoInteractionTest.java) |
| GitHub Actions failed the Unicode assertion after both apps built successfully. | The standalone Java checks depended on the compiler's default source encoding. Compiling the same test with Windows-1252 reproduced the surrogate-pair assertion because the emoji in the UTF-8 source was decoded as multiple unrelated characters. The shared test script now passes `-encoding UTF-8`. The Java checks and Windows loopback passed locally. The public APK and installer were built before this test-only correction. [Hosted failure](https://github.com/vaibhavbaviskar21/Air-Mouse/actions/runs/46425094065) · [Test entry point](android/tests/run.ps1) |

## Milestones and verification

| Milestone or check | Result |
| --- | --- |
| Initial Wi-Fi prototype | Implemented Android touchpad, the Rust console receiver, authenticated UDP, and RTT. Verified tampered-packet and replay rejection on loopback. |
| Android `0.2.0` | Added gyro pointing, tilt compensation, clutch, adjustable sensitivity, and click stabilization. Simulated motion tests passed. |
| Android `0.3.0` and Windows MONO companion | Added the native controls and settings, pairing and discovery, acknowledged keyboard commands, and tray companion. Signed APK verified. The Windows executable built with `--locked`. |
| Motion and interaction tests | Passed simulated gyro, clutch, tilt, sensitivity, click rewind and freeze, posture, calibration, tap, drag, cancellation, Unicode chunking, and acknowledgment matching. [Motion checks](android/tests/AirMouseMotionTest.java) · [MONO checks](android/tests/MonoInteractionTest.java) |
| Protocol integration | Passed Java–Rust loopback checks for authentication, tamper and replay rejection, keyboard capability, command retry acknowledgment, telemetry, and the legacy pointer exchange. [Integration test](android/tests/ProtocolIntegrationTest.java) |
| Windows runtime and appearance | Passed navigation, pause, dark and light appearance, close-to-tray, and exit checks. The Windows pairing QR decoded from a capture with ZXing. The companion also opened and bound to the PC's private Wi-Fi address in a local run. [Companion smoke test](agent/tests/companion-smoke.ps1) |
| Windows x64 test installer | Built the locked Rust release with `windows-gui` and packaged it using Inno Setup 7.1.1. Verified per-user registration, no-argument startup, automatic binding to the private LAN, the **Pair a phone** screen, clean exit, and removal of the executable and uninstall registration. The temporary test used an isolated folder and skipped Start menu shortcut creation. `Get-AuthenticodeSignature` reported `NotSigned`. [Installer source](agent/installer/air.iss) · [Build script](agent/installer/build.ps1) |
| GitHub project site | The static landing page and README share two Android design previews and a fresh Windows overview capture. The local companion smoke test passed before capture. The browser review checked a 375 px layout and three desktop widths from 1280 to 1920 px. Hallmark's automated render checks found no remaining layout, contrast, or focus issues. After enabling Pages, the public page, stylesheet, app images, and fonts all returned HTTP 200. [Site source](docs/index.html) · [Public project site](https://vaibhavbaviskar21.github.io/Air-Mouse/) |
| Public preview packages | Downloaded both release files without GitHub credentials. Their SHA-256 hashes matched the local packages, and the APK signature verification passed. [Release](https://github.com/vaibhavbaviskar21/Air-Mouse/releases/tag/v0.3.2) |
| Build hygiene and CI | Full local Gradle debug APK build and signature verification passed after the buffer compatibility fix. The workflow passed actionlint and uses Windows MSVC for the receiver. GitHub Actions runs the build and tests after a push. [Workflow](.github/workflows/validation.yml) · [Shared test entry point](android/tests/run.ps1) |
| First physical Wi-Fi baseline | One Android 16 phone paired with the Windows receiver. A scripted Touchpad swipe moved the Windows cursor over Wi-Fi. The user confirmed live Air and Touchpad motion. Android showed the low-latency Wi-Fi lock held and reported 11.1 ms p50 and 33.7 ms p99 Wi-Fi RTT across 120 samples. [Baseline results](DEVICE_VALIDATION.md#results) |
| `0.3.1` follow-up | The full Gradle build and locked Rust GNU build passed. The Java sender test recovered the latest totals after concurrent updates and observed final button release. The Rust wheel test passed for fractional carry and signed full detents. Java–Rust integration passed on the new receiver. The APK installed on the baseline phone and the receiver was restarted on the same private Wi-Fi endpoint. Physical scroll and latency comparison is pending. [Sender test](android/tests/TransportSnapshotTest.java) · [Wheel test](agent/src/input.rs) · [Device results](DEVICE_VALIDATION.md#results) |
| Android `0.3.2` | Gradle produced a signed debug APK using the original test key. Gesture regression checks passed for Air and Touchpad double-tap, Touchpad drag and cancellation, opposed pinch, and scrolling with uneven fingers and with keyboard capability absent. Command tests passed for Unicode correction, atomic rejection, and release ordering. Java–Rust loopback passed with the Windows `0.3.1` receiver. ADB reported zero devices. The on-device splash, IME, and gesture-to-Windows checks remain open. [Checks](android/tests/MonoInteractionTest.java) · [Setup and compatibility](README.md#install-on-android) |

## Remaining work and open questions

- Retest the current Android build with the Windows `0.3.1` receiver on the same phone. Check two-finger Touchpad scrolling in a long document, both double-tap gestures, typing and corrections with the installed IME, Learn Air, QR and DNS-SD, and input release across pause, mode changes, and network loss. Compare additional phone models and check layouts, permissions, and TalkBack.
- Measure physical motion-to-display response and, with separate instrumentation, sensor-to-injection latency. The prototype targets under 20 ms p50 and 40 ms p99 sensor-to-injection. There is no physical measurement proving either target yet.
- Determine acceptable click delivery at packet loss levels that hide both pointer button transitions. Measure the effect of Windows relative pointer acceleration on endpoint accuracy under packet loss.
- Check the rendered Air, Touchpad, and Keyboard screens against the retrieved Figma frames at different display sizes and text scaling. Inspect the Windows Figma frame before the next companion visual update.
- Design and implement Bluetooth HID, durable credentials and reconnect across process restarts, and multi-device management before describing these as supported. Code signing and distribution of a production Windows release remain open.

The [next phase in the MONO plan](MONO.md#next-phase--physical-validation-and-input-reliability) prioritizes the [physical-device baseline](DEVICE_VALIDATION.md), then dispatch timing, timestamped measurements, click and coordinate reliability, reconnection, and paste throughput.

For day-to-day setup, start with the [README](README.md). For the original MONO implementation scope and repeatable test commands, see [MONO](MONO.md).
