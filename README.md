# Smart Home Automation – Android app + ESP32
Katyayan School • Created by iTechBuilders

Control lights, fan and an RGB strip over Classic Bluetooth (ESP32, HC-05 or any SPP module).

## Build the APK
Push to GitHub → **Actions → Build APK** runs automatically → download **BTControl-APK** from Artifacts.
(Or open in Android Studio → Build → Build APK.) Needs Android 8.0+.

## Features
| Feature | How to use |
|---|---|
| Lights + fan | Tap card or switch. Fan speed slider 1–5 |
| **Light dimmer** | Brightness slider on each light card (Settings → "Dimmer prefix", default `BR1:` `BR2:` `BR3:`) |
| **RGB strip** | Colour bar + brightness + 9 preset colours |
| **Music party mode** | Tap Start → phone mic listens → RGB strip / dimmable lights dance to the beat |
| **Scenes** | Study / Sleep / Party / All Off. "+ Save current" makes your own. Long-press to delete |
| **Timer** | Long-press any device card, or tap ⏱ Timer → "Turn OFF after 30 min". Runs on ESP32 |
| **Schedule** | 📅 Schedule → device, action, time, days. Saved in ESP32 – works even when phone is away |
| **Usage stats** | 📊 Usage → hours ON today / total, kWh and ₹ cost (set watts per device in Settings) |
| **Battery + sensors** | Card appears automatically when ESP32 sends battery / temperature / humidity |
| **PIN lock** | Settings → Security → App PIN lock (+ fingerprint / face) |
| Voice | "light 1 on", "fan speed 3", "study", "red colour", "music start", "sab band" |
| Custom | Settings: any name, type, ON/OFF command, dimmer prefix, watts, fan speed commands |

After updating from v1: open **Settings → ⋮ → Reset to default** once, so the dimmer prefixes and watts get filled in.

## ESP32
Open `esp32/BTControl_ESP32/BTControl_ESP32.ino` → Board **ESP32 Dev Module** → Upload. Bluetooth name `ESP32_Home`.
Classic ESP32 only (WROOM / DevKit). ESP32-S3 / C3 have no Classic Bluetooth.

Settings at the top of the sketch:
- `RELAY_ACTIVE_LOW` – relay modules that switch ON with LOW (most)
- `LIGHT_PWM` – `true` if lights are LEDs / MOSFET / dimmer module (brightness works). `false` for relays (ON/OFF only)
- `USE_DHT` – `1` if a DHT11/DHT22 is connected (install **DHT sensor library** by Adafruit)
- `BATTERY_PIN` – battery through a 100k + 100k divider (set `-1` if no battery)
- `MUSIC_BLINK_RELAYS` – relays flash on beats (off by default – wears relays)

### Wiring
| Function | GPIO |
|---|---|
| Light 1 / 2 / 3 | 26 / 27 / 14 |
| Fan relay | 13 |
| Fan speed PWM (DC fan MOSFET / dimmer input) | 23 |
| RGB strip R / G / B (via 3 logic-level MOSFETs, e.g. IRLZ44N) | 16 / 17 / 5 |
| Battery (+ through 100k → GPIO34 → 100k → GND) | 34 |
| DHT11 / DHT22 data | 15 |
| Wall buttons 1–4 (to GND) | 32 / 33 / 25 / 4 |
| Status LED | 2 |

GPIO 16/17 are not free on WROVER boards (PSRAM) – move RGB to e.g. 18/19 in that case.

### Command protocol (one per line)
```
A/a B/b C/c D/d        ON/OFF          1..5             fan speed
BR1:70                 brightness       RGB:255,0,128    RGB colour (0,0,0 = off)
MUSIC:180 / MUSIC:OFF  party level      TIME:<sec>       clock sync (sent on connect)
TMR:1800:d / TMRCLR    timer            SCH:0:06:30:127:A / SCHCLR   schedules
STATS / STATSRESET     usage            ? / ALLON / ALLOFF
ESP32 → app:  SENS:bat=87,v=3.95,t=28.4,h=61    STAT:0:3600:86400    TMR:DONE:d
```

⚠️ 230 V AC wiring is dangerous – use proper relay modules, insulation and a fuse, or get an electrician.
