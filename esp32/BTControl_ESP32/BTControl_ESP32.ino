/*
 * Smart Home Automation – ESP32 firmware  (v2)
 * Works with the "Smart Home Automation" Android app over Classic Bluetooth.
 *
 * Board : ESP32 Dev Module / WROOM / WROVER (classic ESP32 – NOT S2/S3/C3)
 * Core  : Arduino-ESP32 2.x or 3.x
 * Libs  : (only if USE_DHT = 1) "DHT sensor library" by Adafruit + "Adafruit Unified Sensor"
 *
 * ---------------- Commands (one per line) ----------------
 *  A/a B/b C/c      Light 1/2/3 ON/OFF          D/d   Fan ON/OFF
 *  1..5             Fan speed
 *  BR1:70           Light 1 brightness 0..100 (PWM, needs LED/MOSFET/dimmer – see LIGHT_PWM)
 *  RGB:255,0,128    RGB strip colour            RGB:0,0,0  = off
 *  MUSIC:180        music level 0..255 (party)  MUSIC:OFF  = stop
 *  TIME:<sec>       set clock (phone's local time, seconds since 1970)
 *  TMR:1800:d       run "d" after 1800 s        TMRCLR     = cancel timers
 *  SCHCLR           delete schedules
 *  SCH:0:06:30:127:A  slot 0, 06:30, days mask (bit0=Mon..bit6=Sun), command "A"
 *  STATS            -> STAT:index:todaySec:totalSec   (one line per load)
 *  STATSRESET       clear usage counters
 *  ? / STATUS       -> all states, brightness, RGB, SENS line
 *  ALLON / ALLOFF
 *
 * ESP32 -> app every 5 s:  SENS:bat=87,v=3.95,chg=0,t=28.4,h=61
 */

#include <Arduino.h>
#include "BluetoothSerial.h"
#include <Preferences.h>

#if !defined(CONFIG_BT_ENABLED) || !defined(CONFIG_BLUEDROID_ENABLED)
#error "Classic Bluetooth not available. Use a classic ESP32 board (not S2/S3/C3)."
#endif

// ======================================================= CONFIG
#define DEVICE_NAME        "ESP32_Home"
const bool RELAY_ACTIVE_LOW = true;    // most relay modules: LOW = ON
const bool LIGHT_PWM        = false;   // true = lights are LEDs / MOSFET / dimmer -> brightness works
                                       // false = lights on relays -> brightness ignored (only ON/OFF)
const bool USE_BUTTONS      = true;    // push buttons to GND
#define STATUS_LED         2

#define FAN_PWM_PIN        23          // fan speed PWM (DC fan MOSFET / dimmer module)
#define FAN_SPEED_LEVELS   5

#define RGB_R_PIN          16          // RGB strip via 3 MOSFETs (common-anode 12V strip)
#define RGB_G_PIN          17
#define RGB_B_PIN          5
const bool RGB_INVERT       = false;   // true for common-anode LED wired directly to ESP32

#define BATTERY_PIN        34          // battery via 100k/100k divider (half voltage). -1 = none
#define BATTERY_DIVIDER    2.0
#define CHARGE_PIN         -1          // TP4056 "CHRG" pin (LOW while charging). -1 = none

#define USE_DHT            0           // 1 = DHT11/DHT22 connected (install Adafruit DHT library)
#define DHT_PIN            15
#define DHT_TYPE           DHT22       // or DHT11

#define MUSIC_BLINK_RELAYS false       // true = relay lights also flash on beats (wears relays!)

struct Load {
  const char* name;
  uint8_t     pin;
  const char* onCmd;
  const char* offCmd;
  const char* dimPrefix;   // "" = no dimmer
  int8_t      buttonPin;   // -1 = none
  bool        isFan;
  bool        state;
  uint8_t     brightness;  // 0..100
};

Load loads[] = {
  // name      pin  ON   OFF  dimmer  button fan
  { "Light 1", 26, "A", "a", "BR1:",  32,  false, false, 100 },
  { "Light 2", 27, "B", "b", "BR2:",  33,  false, false, 100 },
  { "Light 3", 14, "C", "c", "BR3:",  25,  false, false, 100 },
  { "Fan",     13, "D", "d", "",      4,   true,  false, 100 },
};
const int LOAD_COUNT = sizeof(loads) / sizeof(loads[0]);
const char* fanSpeedCmds[FAN_SPEED_LEVELS] = { "1", "2", "3", "4", "5" };
// ===============================================================

#if USE_DHT
#include <DHT.h>
DHT dht(DHT_PIN, DHT_TYPE);
#endif

BluetoothSerial SerialBT;
Preferences     prefs;

int      fanSpeed = FAN_SPEED_LEVELS;
uint8_t  rgbR = 0, rgbG = 0, rgbB = 0;
bool     musicMode = false;
float    musicHue = 0;
unsigned long lastMusic = 0;

String   rxBuf;
unsigned long lastRx = 0;
bool     lastBtn[8];
unsigned long lastBtnChange[8];

// ---- clock (set by app) ----
bool          clockSet = false;
uint32_t      clockBase = 0;       // local seconds at sync
unsigned long clockMillis = 0;
uint32_t nowSec() { return clockBase + (millis() - clockMillis) / 1000; }

// ---- timers ----
struct Timer { bool used; unsigned long due; String cmd; };
Timer timers[8];

// ---- schedules ----
#define MAX_SCH 10
struct Sched { bool used; uint8_t h, m, mask; String cmd; };
Sched sch[MAX_SCH];
int lastSchMinute = -1;

// ---- usage stats ----
uint32_t useToday[8], useTotal[8];
uint32_t statsDay = 0;
unsigned long lastSecond = 0, lastStatsSave = 0, lastSens = 0;

// =============================================================== PWM helpers
// Channels for core 2.x: 0..2 lights, 3 fan, 4..6 RGB
void pwmAttach(uint8_t pin, uint8_t ch) {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcAttach(pin, 5000, 8);
#else
  ledcSetup(ch, 5000, 8);
  ledcAttachPin(pin, ch);
#endif
}
void pwmOut(uint8_t pin, uint8_t ch, uint32_t duty) {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcWrite(pin, duty);
#else
  ledcWrite(ch, duty);
#endif
}

void reply(const String& s) {
  if (SerialBT.hasClient()) SerialBT.println(s);
  Serial.println(s);
}

// =============================================================== outputs
void applyFanPwm() {
  for (int i = 0; i < LOAD_COUNT; i++) if (loads[i].isFan) {
    uint32_t duty = loads[i].state ? map(fanSpeed, 0, FAN_SPEED_LEVELS, 0, 255) : 0;
    pwmOut(FAN_PWM_PIN, 3, duty);
  }
}

void writeLoad(int i) {
  Load& L = loads[i];
  if (LIGHT_PWM && !L.isFan && L.dimPrefix[0] && i < 3) {
    uint32_t duty = L.state ? map(L.brightness, 0, 100, 0, 255) : 0;
    if (RELAY_ACTIVE_LOW) duty = 255 - duty;
    pwmOut(L.pin, i, duty);
  } else {
    bool level = L.state;
    if (RELAY_ACTIVE_LOW) level = !level;
    digitalWrite(L.pin, level ? HIGH : LOW);
  }
  if (L.isFan) applyFanPwm();
}

void writeRgb(uint8_t r, uint8_t g, uint8_t b) {
  if (RGB_INVERT) { r = 255 - r; g = 255 - g; b = 255 - b; }
  pwmOut(RGB_R_PIN, 4, r);
  pwmOut(RGB_G_PIN, 5, g);
  pwmOut(RGB_B_PIN, 6, b);
}

void saveState() {
  for (int i = 0; i < LOAD_COUNT; i++) {
    char k[6];
    snprintf(k, sizeof(k), "s%d", i); prefs.putBool(k, loads[i].state);
    snprintf(k, sizeof(k), "b%d", i); prefs.putUChar(k, loads[i].brightness);
  }
  prefs.putInt("fan", fanSpeed);
  prefs.putUInt("rgb", ((uint32_t)rgbR << 16) | ((uint32_t)rgbG << 8) | rgbB);
}

void setLoad(int i, bool on, bool notify = true) {
  loads[i].state = on;
  writeLoad(i);
  saveState();
  if (notify) reply(on ? loads[i].onCmd : loads[i].offCmd);
}

void setFanSpeed(int level) {
  fanSpeed = constrain(level, 1, FAN_SPEED_LEVELS);
  for (int i = 0; i < LOAD_COUNT; i++)
    if (loads[i].isFan && !loads[i].state) { loads[i].state = true; writeLoad(i); reply(loads[i].onCmd); }
  applyFanPwm();
  saveState();
  reply(fanSpeedCmds[fanSpeed - 1]);
}

void setBrightness(int i, int v) {
  loads[i].brightness = constrain(v, 0, 100);
  if (loads[i].brightness > 0 && !loads[i].state) { loads[i].state = true; reply(loads[i].onCmd); }
  writeLoad(i);
  saveState();
  reply(String(loads[i].dimPrefix) + loads[i].brightness);
}

void setRgb(uint8_t r, uint8_t g, uint8_t b) {
  rgbR = r; rgbG = g; rgbB = b;
  if (!musicMode) writeRgb(r, g, b);
  saveState();
  reply("RGB:" + String(r) + "," + String(g) + "," + String(b));
}

// =============================================================== sensors
void sendSensors() {
  String s = "SENS:";
  bool any = false;
#if BATTERY_PIN >= 0
  uint32_t mv = 0;
  for (int k = 0; k < 8; k++) mv += analogReadMilliVolts(BATTERY_PIN);
  float v = (mv / 8.0f) / 1000.0f * BATTERY_DIVIDER;
  if (v > 2.8f && v < 4.6f) {        // battery connected (ignore floating pin)
    int pct = constrain((int)((v - 3.3f) / (4.2f - 3.3f) * 100), 0, 100);
    s += "bat=" + String(pct) + ",v=" + String(v, 2);
    any = true;
#if CHARGE_PIN >= 0
    s += ",chg=" + String(digitalRead(CHARGE_PIN) == LOW ? 1 : 0);
#endif
  }
#endif
#if USE_DHT
  float t = dht.readTemperature();
  float h = dht.readHumidity();
  if (!isnan(t)) { s += String(any ? "," : "") + "t=" + String(t, 1); any = true; }
  if (!isnan(h)) { s += String(any ? "," : "") + "h=" + String((int)h); any = true; }
#endif
  if (any) reply(s);
}

// =============================================================== music party
void hsvToRgb(float h, float v, uint8_t& r, uint8_t& g, uint8_t& b) {
  float c = v, x = c * (1 - fabs(fmod(h / 60.0f, 2) - 1));
  float rr = 0, gg = 0, bb = 0;
  if (h < 60)       { rr = c; gg = x; }
  else if (h < 120) { rr = x; gg = c; }
  else if (h < 180) { gg = c; bb = x; }
  else if (h < 240) { gg = x; bb = c; }
  else if (h < 300) { rr = x; bb = c; }
  else              { rr = c; bb = x; }
  r = rr * 255; g = gg * 255; b = bb * 255;
}

void musicLevel(int lvl) {
  static int prev = 0;
  musicMode = true;
  lastMusic = millis();
  bool beat = lvl > 120 && lvl > prev + 40;
  prev = lvl;
  musicHue += beat ? 45 : 2;
  if (musicHue >= 360) musicHue -= 360;
  float v = 0.08f + 0.92f * (lvl / 255.0f);
  uint8_t r, g, b;
  hsvToRgb(musicHue, v, r, g, b);
  writeRgb(r, g, b);

  for (int i = 0; i < LOAD_COUNT && i < 3; i++) {
    if (loads[i].isFan || !loads[i].state) continue;
    if (LIGHT_PWM && loads[i].dimPrefix[0]) {
      uint32_t duty = map(constrain(lvl, 20, 255), 0, 255, 0, 255);
      if (RELAY_ACTIVE_LOW) duty = 255 - duty;
      pwmOut(loads[i].pin, i, duty);
    } else if (MUSIC_BLINK_RELAYS && beat) {
      bool level = (i + (int)(musicHue / 45)) % 2;
      if (RELAY_ACTIVE_LOW) level = !level;
      digitalWrite(loads[i].pin, level ? HIGH : LOW);
    }
  }
}

void musicStop() {
  if (!musicMode) return;
  musicMode = false;
  writeRgb(rgbR, rgbG, rgbB);
  for (int i = 0; i < LOAD_COUNT; i++) writeLoad(i);   // restore real states
}

// =============================================================== schedules
void saveSchedules() {
  for (int i = 0; i < MAX_SCH; i++) {
    char k[6]; snprintf(k, sizeof(k), "c%d", i);
    if (sch[i].used) {
      char buf[48];
      snprintf(buf, sizeof(buf), "%d:%d:%d:%s", sch[i].h, sch[i].m, sch[i].mask, sch[i].cmd.c_str());
      prefs.putString(k, buf);
    } else prefs.remove(k);
  }
}

void loadSchedules() {
  for (int i = 0; i < MAX_SCH; i++) {
    char k[6]; snprintf(k, sizeof(k), "c%d", i);
    String v = prefs.getString(k, "");
    sch[i].used = false;
    if (v.length() == 0) continue;
    int a = v.indexOf(':'), b = v.indexOf(':', a + 1), c = v.indexOf(':', b + 1);
    if (a < 0 || b < 0 || c < 0) continue;
    sch[i].h = v.substring(0, a).toInt();
    sch[i].m = v.substring(a + 1, b).toInt();
    sch[i].mask = v.substring(b + 1, c).toInt();
    sch[i].cmd = v.substring(c + 1);
    sch[i].used = true;
  }
}

bool runCommand(const String& c);   // forward

void checkSchedules() {
  if (!clockSet) return;
  uint32_t t = nowSec();
  int minuteOfDay = (t % 86400) / 60;
  if (minuteOfDay == lastSchMinute) return;
  lastSchMinute = minuteOfDay;
  int weekday = ((t / 86400) + 3) % 7;          // 1970-01-01 = Thursday -> Mon = 0
  for (int i = 0; i < MAX_SCH; i++) {
    if (!sch[i].used) continue;
    if (sch[i].h * 60 + sch[i].m != minuteOfDay) continue;
    if (!(sch[i].mask & (1 << weekday))) continue;
    Serial.println("Schedule " + String(i) + " -> " + sch[i].cmd);
    runCommand(sch[i].cmd);
  }
}

// =============================================================== usage stats
void loadStats() {
  for (int i = 0; i < LOAD_COUNT && i < 8; i++) {
    char k[6];
    snprintf(k, sizeof(k), "u%d", i); useToday[i] = prefs.getUInt(k, 0);
    snprintf(k, sizeof(k), "t%d", i); useTotal[i] = prefs.getUInt(k, 0);
  }
  statsDay = prefs.getUInt("sday", 0);
}

void saveStats() {
  for (int i = 0; i < LOAD_COUNT && i < 8; i++) {
    char k[6];
    snprintf(k, sizeof(k), "u%d", i); prefs.putUInt(k, useToday[i]);
    snprintf(k, sizeof(k), "t%d", i); prefs.putUInt(k, useTotal[i]);
  }
  prefs.putUInt("sday", statsDay);
}

void everySecond() {
  for (int i = 0; i < LOAD_COUNT && i < 8; i++)
    if (loads[i].state) { useToday[i]++; useTotal[i]++; }
  if (clockSet) {
    uint32_t day = nowSec() / 86400;
    if (statsDay != day) {
      if (statsDay != 0) for (int i = 0; i < 8; i++) useToday[i] = 0;   // new day
      statsDay = day;
    }
  }
}

// =============================================================== commands
void sendStatus() {
  for (int i = 0; i < LOAD_COUNT; i++) {
    reply(loads[i].state ? loads[i].onCmd : loads[i].offCmd);
    if (loads[i].dimPrefix[0]) reply(String(loads[i].dimPrefix) + loads[i].brightness);
    if (loads[i].isFan && loads[i].state) reply(fanSpeedCmds[fanSpeed - 1]);
  }
  reply("RGB:" + String(rgbR) + "," + String(rgbG) + "," + String(rgbB));
  sendSensors();
}

bool runCommand(const String& c) {
  if (c == "?" || c == "STATUS") { sendStatus(); return true; }
  if (c == "ALLON")  { for (int i = 0; i < LOAD_COUNT; i++) setLoad(i, true);  return true; }
  if (c == "ALLOFF") { for (int i = 0; i < LOAD_COUNT; i++) setLoad(i, false); return true; }

  if (c.startsWith("RGB:")) {
    int a = c.indexOf(',', 4), b = c.indexOf(',', a + 1);
    if (a > 0 && b > 0)
      setRgb(constrain(c.substring(4, a).toInt(), 0, 255),
             constrain(c.substring(a + 1, b).toInt(), 0, 255),
             constrain(c.substring(b + 1).toInt(), 0, 255));
    return true;
  }
  if (c.startsWith("MUSIC:")) {
    String v = c.substring(6);
    if (v == "OFF") musicStop(); else musicLevel(constrain(v.toInt(), 0, 255));
    return true;
  }
  if (c.startsWith("TIME:")) {
    clockBase = (uint32_t)strtoul(c.substring(5).c_str(), nullptr, 10);
    clockMillis = millis();
    clockSet = true;
    lastSchMinute = -1;
    reply("TIME:OK");
    return true;
  }
  if (c.startsWith("TMR:")) {
    int a = c.indexOf(':', 4);
    if (a < 0) return true;
    unsigned long sec = strtoul(c.substring(4, a).c_str(), nullptr, 10);
    String cmd = c.substring(a + 1);
    for (int i = 0; i < 8; i++) if (!timers[i].used) {
      timers[i].used = true; timers[i].due = millis() + sec * 1000UL; timers[i].cmd = cmd;
      reply("TMR:OK:" + String(sec) + ":" + cmd);
      return true;
    }
    reply("TMR:FULL");
    return true;
  }
  if (c == "TMRCLR") { for (int i = 0; i < 8; i++) timers[i].used = false; reply("TMR:CLEARED"); return true; }
  if (c == "SCHCLR") { for (int i = 0; i < MAX_SCH; i++) sch[i].used = false; saveSchedules(); reply("SCH:CLEARED"); return true; }
  if (c.startsWith("SCH:")) {
    // SCH:slot:HH:MM:mask:cmd
    int p1 = c.indexOf(':', 4), p2 = c.indexOf(':', p1 + 1), p3 = c.indexOf(':', p2 + 1), p4 = c.indexOf(':', p3 + 1);
    if (p1 < 0 || p2 < 0 || p3 < 0 || p4 < 0) return true;
    int slot = c.substring(4, p1).toInt();
    if (slot < 0 || slot >= MAX_SCH) return true;
    sch[slot].h = c.substring(p1 + 1, p2).toInt();
    sch[slot].m = c.substring(p2 + 1, p3).toInt();
    sch[slot].mask = c.substring(p3 + 1, p4).toInt();
    sch[slot].cmd = c.substring(p4 + 1);
    sch[slot].used = true;
    saveSchedules();
    reply("SCH:OK:" + String(slot));
    return true;
  }
  if (c == "STATS") {
    for (int i = 0; i < LOAD_COUNT && i < 8; i++)
      reply("STAT:" + String(i) + ":" + String(useToday[i]) + ":" + String(useTotal[i]));
    return true;
  }
  if (c == "STATSRESET") {
    for (int i = 0; i < 8; i++) { useToday[i] = 0; useTotal[i] = 0; }
    saveStats(); reply("STATS:RESET");
    return true;
  }

  for (int i = 0; i < LOAD_COUNT; i++) {
    if (c == loads[i].onCmd)  { setLoad(i, true);  return true; }
    if (c == loads[i].offCmd) { setLoad(i, false); return true; }
    if (loads[i].dimPrefix[0] && c.startsWith(loads[i].dimPrefix)) {
      setBrightness(i, c.substring(strlen(loads[i].dimPrefix)).toInt());
      return true;
    }
  }
  for (int s = 0; s < FAN_SPEED_LEVELS; s++)
    if (c == fanSpeedCmds[s]) { setFanSpeed(s + 1); return true; }
  return false;
}

void processToken(String t) {
  t.trim();
  if (t.length() == 0) return;
  if (runCommand(t)) return;
  bool any = false;                       // e.g. "AbD" sent without separators
  for (unsigned int k = 0; k < t.length(); k++)
    if (runCommand(String(t[k]))) any = true;
  if (!any) reply("ERR:" + t);
}

void readBluetooth() {
  while (SerialBT.available()) {
    char ch = (char)SerialBT.read();
    lastRx = millis();
    if (ch == '\n' || ch == '\r') { processToken(rxBuf); rxBuf = ""; }
    else if (rxBuf.length() < 80) rxBuf += ch;
  }
  if (rxBuf.length() && millis() - lastRx > 60) { processToken(rxBuf); rxBuf = ""; }
}

void readButtons() {
  if (!USE_BUTTONS) return;
  for (int i = 0; i < LOAD_COUNT && i < 8; i++) {
    if (loads[i].buttonPin < 0) continue;
    bool pressed = digitalRead(loads[i].buttonPin) == LOW;
    if (pressed != lastBtn[i] && millis() - lastBtnChange[i] > 40) {
      lastBtnChange[i] = millis();
      lastBtn[i] = pressed;
      if (pressed) setLoad(i, !loads[i].state);
    }
  }
}

void checkTimers() {
  for (int i = 0; i < 8; i++) {
    if (timers[i].used && (long)(millis() - timers[i].due) >= 0) {
      timers[i].used = false;
      String cmd = timers[i].cmd;
      runCommand(cmd);
      reply("TMR:DONE:" + cmd);
    }
  }
}

// =============================================================== setup / loop
void setup() {
  Serial.begin(115200);
  pinMode(STATUS_LED, OUTPUT);
  prefs.begin("btctrl", false);

  fanSpeed = constrain(prefs.getInt("fan", FAN_SPEED_LEVELS), 1, FAN_SPEED_LEVELS);
  uint32_t rgb = prefs.getUInt("rgb", 0);
  rgbR = (rgb >> 16) & 0xFF; rgbG = (rgb >> 8) & 0xFF; rgbB = rgb & 0xFF;

  pwmAttach(FAN_PWM_PIN, 3);
  pwmAttach(RGB_R_PIN, 4); pwmAttach(RGB_G_PIN, 5); pwmAttach(RGB_B_PIN, 6);
  writeRgb(rgbR, rgbG, rgbB);

  for (int i = 0; i < LOAD_COUNT; i++) {
    char k[6];
    snprintf(k, sizeof(k), "s%d", i); loads[i].state = prefs.getBool(k, false);
    snprintf(k, sizeof(k), "b%d", i); loads[i].brightness = prefs.getUChar(k, 100);
    if (LIGHT_PWM && !loads[i].isFan && loads[i].dimPrefix[0] && i < 3) pwmAttach(loads[i].pin, i);
    else pinMode(loads[i].pin, OUTPUT);
    writeLoad(i);
    if (USE_BUTTONS && loads[i].buttonPin >= 0) pinMode(loads[i].buttonPin, INPUT_PULLUP);
  }
#if CHARGE_PIN >= 0
  pinMode(CHARGE_PIN, INPUT_PULLUP);
#endif
#if USE_DHT
  dht.begin();
#endif
  loadSchedules();
  loadStats();

  SerialBT.begin(DEVICE_NAME);
  Serial.println("Bluetooth ready: " DEVICE_NAME);
}

void loop() {
  readBluetooth();
  readButtons();
  checkTimers();

  if (musicMode && millis() - lastMusic > 3000) musicStop();   // phone stopped sending

  if (millis() - lastSecond >= 1000) {
    lastSecond += 1000;
    everySecond();
    checkSchedules();
  }
  if (millis() - lastStatsSave > 300000UL) { lastStatsSave = millis(); saveStats(); }   // every 5 min
  if (millis() - lastSens > 5000) { lastSens = millis(); if (SerialBT.hasClient()) sendSensors(); }

  digitalWrite(STATUS_LED, SerialBT.hasClient() ? HIGH : (millis() / 500) % 2);

  if (Serial.available()) processToken(Serial.readStringUntil('\n'));
  delay(2);
}
