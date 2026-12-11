# BT Home Control – Android app + ESP32

Control 3 lights + 1 fan (or any loads) over Classic Bluetooth.
Works with ESP32, HC-05, HC-06 or any SPP Bluetooth module.

## Build the APK
1. Install Android Studio (latest) → **Open** the `BTControl` folder.
2. Let Gradle sync finish (first time downloads ~1 GB).
3. **Build → Build App Bundle(s) / APK(s) → Build APK(s)**
4. APK: `app/build/outputs/apk/debug/app-debug.apk` → copy to phone and install.
   (Release APK: Build → Generate Signed Bundle / APK → APK, with your own keystore.)

Needs Android 8.0+.

## App features
- Asks for all needed permissions itself (Nearby devices on Android 12+, Location on Android 11 and below), turns Bluetooth on
- Paired device list + **Scan** for new devices, auto-connect to the last device, auto-reconnect if the link drops (5 tries)
- 3 light cards + fan card (tap the card or the switch), fan speed slider 1–5 with a spinning fan icon
- **Custom solution**: Settings → change name, type (Light/Fan/Socket), ON command, OFF command and fan speed commands, add/remove switches
- ALL ON / ALL OFF (custom group command, or each command one by one)
- Two-way sync: ESP32 sends states back, so physical buttons and other phones show correctly in the app
- Voice control (mic icon): "light 1 on", "light two off", "fan speed 3", "fan band karo", "sab band", "all on"
- Terminal to send any text and see replies
- Choose what is added after each command: nothing / `\n` / `\r\n`
- Dark mode, vibrate on tap

## Default commands
| Load    | ON | OFF |
|---------|----|-----|
| Light 1 | A  | a   |
| Light 2 | B  | b   |
| Light 3 | C  | c   |
| Fan     | D  | d   |
| Fan speed 1–5 | 1 2 3 4 5 | |
| Status request | ? | |

## ESP32
Open `esp32/BTControl_ESP32/BTControl_ESP32.ino` in Arduino IDE → Board: **ESP32 Dev Module** → Upload.
Bluetooth name: `ESP32_Home`. Pair it from the app (Scan) or phone Bluetooth settings.

> Use a classic ESP32 (WROOM/WROVER/DevKit). ESP32-S3 / C3 / S2 have **no Classic Bluetooth** and need a BLE version.

### Wiring (default)
| Function | ESP32 GPIO | Goes to |
|----------|-----------|---------|
| Light 1 relay | 26 | Relay IN1 |
| Light 2 relay | 27 | Relay IN2 |
| Light 3 relay | 14 | Relay IN3 |
| Fan relay     | 13 | Relay IN4 |
| Fan speed PWM | 23 | MOSFET gate (DC fan) / dimmer module input |
| Button 1–4 (optional, to GND) | 32, 33, 25, 4 | Push buttons |
| Status LED    | 2  | On-board LED |
| Relay VCC / GND | 5V (VIN) / GND | |

- Relay module active LOW → `RELAY_ACTIVE_LOW = true` (change if yours is active HIGH).
- AC fan speed needs a triac dimmer module or relay-capacitor regulator. PWM pin 23 is for DC fans / dimmer modules; the fan relay (13) switches it ON/OFF.
- States are saved in flash and restored after a power cut.

⚠️ 230 V AC wiring is dangerous – use proper relay modules, insulation and a fuse, or get an electrician to do it.
