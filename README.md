# air. — Air Mouse

Use your Android phone as a wireless mouse, touchpad, and keyboard for Windows. Both devices connect over the same Wi-Fi network. Pair them by scanning a QR code.

[Visit the landing page](https://vaibhavbaviskar21.github.io/Air-Mouse/) · [Release notes](https://github.com/vaibhavbaviskar21/Air-Mouse/releases/tag/v0.3.2) · [Project implementation](PROJECT_IMPLEMENTATION.md)

## Downloads

Install both apps and connect your phone and PC to the same private Wi-Fi network.

| Device | Download |
| --- | --- |
| Windows 10 or later, x64 | [Windows installer (.exe)](https://github.com/vaibhavbaviskar21/Air-Mouse/releases/download/v0.3.2/air-windows-x64-0.3.1-setup.exe) |
| Android 10 or later | [Android app (.apk)](https://github.com/vaibhavbaviskar21/Air-Mouse/releases/download/v0.3.2/air-android-0.3.2.apk) |

### Install on Windows

Run the installer, open **air** from the Start menu, and choose **Pair a phone**. This preview uses an unsigned Windows installer, so Windows may show a warning.

### Install on Android

Open the APK on your phone. Android may ask you to allow installation from the browser or file manager you used. Open **air.**, choose **Devices**, and scan the QR code from Windows. Air mouse mode needs a gyroscope and gravity sensor.

### Pair the apps

Use the same private Wi-Fi network on both devices. If Windows Firewall prompts you, allow the companion on that private network. Open **Air**, **Touchpad**, or **Keyboard** after pairing. Generate a fresh pairing code if you restart either app.

## See the apps

**Android** · Air mouse and Touchpad design previews

<img src="docs/assets/android-air.png" alt="Air mouse design showing the hold-to-aim control and click buttons" width="220">
<img src="docs/assets/android-touchpad.png" alt="Touchpad design showing the swipe surface and click buttons" width="220">

**Windows** · The companion shows pairing, connected devices, and connection details.

<img src="docs/assets/windows-companion.png" alt="Windows companion overview with pairing, diagnostics, and input controls" width="730">

## What you can do

| Control | How you use it |
| --- | --- |
| **Air mouse** | Hold the center of the screen and turn your wrist to aim. Lift your thumb to stop. Open **Learn Air** to calibrate and practise. |
| **Touchpad** | Swipe with one finger to move and two to scroll. Double-tap the surface in either pointer mode for one left-click. |
| **Live keyboard** | Open **Keyboard** and type with the keyboard already installed on your phone. Committed text goes to the active Windows app. |

## How it works

```mermaid
flowchart LR
    A["Android app<br/>Motion, taps, and typing"] --> B["Same Wi-Fi network<br/>Encrypted input"]
    B --> C["Windows companion<br/>Mouse and keyboard actions"]
    C -.->|QR code pairs the phone| A
```

The phone reads your input and sends it directly to the Windows companion. Windows moves the pointer or enters the text in the active app. Pairing and input run on your local network.

## Build from source

### Build the Windows companion

Use a Windows PC with a Rust toolchain. From the project folder, run the companion.

```powershell
cargo run --release --locked --manifest-path agent/Cargo.toml
```

To build the optional Windows x64 installer, use Inno Setup 7 with `ISCC.exe` on your PATH.

```powershell
cargo build --release --locked --features windows-gui --manifest-path agent/Cargo.toml
& agent/installer/build.ps1 -Binary agent/target/release/jadoo-agent.exe
```

The build script places the unsigned test installer in `.tools/windows-installer/`. Use `-Compiler` if Inno Setup is installed elsewhere.

### Build the Android app

Use JDK 17 or later, Gradle 8.13, and Android SDK Platform 36. The app runs on Android 10 or later. Air mouse mode needs a gyroscope and gravity sensor.

```powershell
gradle -p android :app:assembleDebug
```

The build writes `android/app/build/outputs/apk/debug/app-debug.apk`. Android `0.3.2` works with the Windows `0.3.1` companion.

## Protocol and compatibility

The apps use authenticated UDP to send pointer updates and keyboard commands. The pairing code contains a short-lived key. Share it only with the phone you want to connect. The Windows companion accepts one phone at a time.

See the [project implementation](PROJECT_IMPLEMENTATION.md) for the protocol, design decisions, known limits, and testing history. The [validation guide](MONO.md#validation) has the test commands.
