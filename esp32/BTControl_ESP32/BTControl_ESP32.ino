/*
 * BT Home Control – ESP32 firmware
 * 3 lights + 1 fan over Classic Bluetooth (works with the BT Home Control app)
 *
 * Board : ESP32 Dev Module / ESP32-WROOM / ESP32-WROVER (classic ESP32)
 *         NOT ESP32-S2 / S3 / C3 (they have no Classic Bluetooth)
 * Core  : Arduino-ESP32 2.x or 3.x
 *
 * Default commands (change in app Settings AND below if you want):
 *   A / a  -> Light 1 ON / OFF
 *   B / b  -> Light 2 ON / OFF
 *   C / c  -> Light 3 ON / OFF
 *   D / d  -> Fan ON / OFF
 *   1..5   -> Fan speed 1..5 (PWM on FAN_PWM_PIN)
 *   ?      -> send all current states back (app syncs its buttons)
 *   ALLON / ALLOFF -> everything ON / OFF
 *
 * Extras:
 *   - States saved in flash -> restored after power cut
 *   - Optional manual push buttons (toggle) – app updates automatically
 *   - Status LED: blinking = waiting for phone, solid = connected
 */

#include <Arduino.h>
#include "BluetoothSerial.h"
#include <Preferences.h>

#if !defined(CONFIG_BT_ENABLED) || !defined(CONFIG_BLUEDROID_ENABLED)
#error "Classic Bluetooth not available. Use a classic ESP32 board (not S2/S3/C3)."
#endif

// ------------------------------------------------------------------ CONFIG
#define DEVICE_NAME        "ESP32_Home"   // name shown in the app's device list
const bool RELAY_ACTIVE_LOW = true;       // most 5V relay modules turn ON with LOW
const bool USE_BUTTONS      = true;       // manual push buttons (to GND) on the pins below
#define STATUS_LED         2              // on-board LED
#define FAN_PWM_PIN        23             // PWM for DC fan (MOSFET) / dimmer module input
#define FAN_SPEED_LEVELS   5

struct Load {
  const char* name;
  uint8_t     relayPin;
  const char* onCmd;
  const char* offCmd;
  int8_t      buttonPin;   // -1 = no button
  bool        isFan;
  bool        state;
};

Load loads[] = {
  // name       relay  ON   OFF  button  fan?
  { "Light 1",  26,    "A", "a", 32,     false, false },
  { "Light 2",  27,    "B", "b", 33,     false, false },
  { "Light 3",  14,    "C", "c", 25,     false, false },
  { "Fan",      13,    "D", "d", 4,      true,  false },
};
const int LOAD_COUNT = sizeof(loads) / sizeof(loads[0]);

// Fan speed commands, index 0 = speed 1
const char* fanSpeedCmds[FAN_SPEED_LEVELS] = { "1", "2", "3", "4", "5" };
// ------------------------------------------------------------------------

BluetoothSerial SerialBT;
Preferences     prefs;

int  fanSpeed = FAN_SPEED_LEVELS;          // last selected speed (1..5)
String rxBuf;
unsigned long lastRx = 0;

bool          lastBtn[8];
unsigned long lastBtnChange[8];

// ---------------------------------------------------------------- PWM (core 2.x & 3.x)
void pwmSetup() {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcAttach(FAN_PWM_PIN, 5000, 8);
#else
  ledcSetup(0, 5000, 8);
  ledcAttachPin(FAN_PWM_PIN, 0);
#endif
}
void pwmWrite(uint32_t duty) {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcWrite(FAN_PWM_PIN, duty);
#else
  ledcWrite(0, duty);
#endif
}

// ---------------------------------------------------------------- outputs
void applyFanPwm() {
  int fi = -1;
  for (int i = 0; i < LOAD_COUNT; i++) if (loads[i].isFan) fi = i;
  if (fi < 0) return;
  uint32_t duty = loads[fi].state ? map(fanSpeed, 0, FAN_SPEED_LEVELS, 0, 255) : 0;
  pwmWrite(duty);
}

void writeRelay(int i) {
  bool level = loads[i].state;
  if (RELAY_ACTIVE_LOW) level = !level;
  digitalWrite(loads[i].relayPin, level ? HIGH : LOW);
  if (loads[i].isFan) applyFanPwm();
}

void saveState() {
  for (int i = 0; i < LOAD_COUNT; i++) {
    char key[6]; snprintf(key, sizeof(key), "s%d", i);
    prefs.putBool(key, loads[i].state);
  }
  prefs.putInt("fan", fanSpeed);
}

void reply(const char* s) {
  if (SerialBT.hasClient()) SerialBT.println(s);
  Serial.println(s);
}

void setLoad(int i, bool on, bool notify = true) {
  loads[i].state = on;
  writeRelay(i);
  saveState();
  if (notify) reply(on ? loads[i].onCmd : loads[i].offCmd);   // app syncs from this
}

void setFanSpeed(int level) {
  level = constrain(level, 1, FAN_SPEED_LEVELS);
  fanSpeed = level;
  for (int i = 0; i < LOAD_COUNT; i++) {
    if (loads[i].isFan && !loads[i].state) { loads[i].state = true; writeRelay(i); reply(loads[i].onCmd); }
  }
  applyFanPwm();
  saveState();
  reply(fanSpeedCmds[level - 1]);
}

void sendStatus() {
  for (int i = 0; i < LOAD_COUNT; i++) {
    reply(loads[i].state ? loads[i].onCmd : loads[i].offCmd);
    if (loads[i].isFan && loads[i].state) reply(fanSpeedCmds[fanSpeed - 1]);
  }
}

// ---------------------------------------------------------------- commands
bool runCommand(const String& c) {
  if (c == "?" || c == "STATUS") { sendStatus(); return true; }
  if (c == "ALLON")  { for (int i = 0; i < LOAD_COUNT; i++) setLoad(i, true);  return true; }
  if (c == "ALLOFF") { for (int i = 0; i < LOAD_COUNT; i++) setLoad(i, false); return true; }

  for (int i = 0; i < LOAD_COUNT; i++) {
    if (c == loads[i].onCmd)  { setLoad(i, true);  return true; }
    if (c == loads[i].offCmd) { setLoad(i, false); return true; }
  }
  for (int s = 0; s < FAN_SPEED_LEVELS; s++) {
    if (c == fanSpeedCmds[s]) { setFanSpeed(s + 1); return true; }
  }
  return false;
}

void processToken(String t) {
  t.trim();
  if (t.length() == 0) return;
  if (runCommand(t)) return;
  // Not a known word -> try each character (e.g. "AbD" or "D3" sent without separator)
  bool any = false;
  for (unsigned int k = 0; k < t.length(); k++) {
    if (runCommand(String(t[k]))) any = true;
  }
  if (!any) reply(("ERR:" + t).c_str());
}

void readBluetooth() {
  while (SerialBT.available()) {
    char ch = (char)SerialBT.read();
    lastRx = millis();
    if (ch == '\n' || ch == '\r') {
      processToken(rxBuf);
      rxBuf = "";
    } else if (rxBuf.length() < 64) {
      rxBuf += ch;
    }
  }
  // App set to "send nothing after command": process after short silence
  if (rxBuf.length() && millis() - lastRx > 60) {
    processToken(rxBuf);
    rxBuf = "";
  }
}

// ---------------------------------------------------------------- buttons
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

// ---------------------------------------------------------------- status LED
void statusLed() {
  if (SerialBT.hasClient()) digitalWrite(STATUS_LED, HIGH);
  else digitalWrite(STATUS_LED, (millis() / 500) % 2);
}

// ---------------------------------------------------------------- setup / loop
void setup() {
  Serial.begin(115200);
  pinMode(STATUS_LED, OUTPUT);
  pwmSetup();

  prefs.begin("btctrl", false);
  fanSpeed = constrain(prefs.getInt("fan", FAN_SPEED_LEVELS), 1, FAN_SPEED_LEVELS);

  for (int i = 0; i < LOAD_COUNT; i++) {
    pinMode(loads[i].relayPin, OUTPUT);
    char key[6]; snprintf(key, sizeof(key), "s%d", i);
    loads[i].state = prefs.getBool(key, false);   // restore after power cut
    writeRelay(i);
    if (USE_BUTTONS && loads[i].buttonPin >= 0) {
      pinMode(loads[i].buttonPin, INPUT_PULLUP);
      lastBtn[i] = false;
      lastBtnChange[i] = 0;
    }
  }

  SerialBT.begin(DEVICE_NAME);
  Serial.println("Bluetooth ready: " DEVICE_NAME);
}

void loop() {
  readBluetooth();
  readButtons();
  statusLed();

  // Commands from USB Serial Monitor too (for testing)
  if (Serial.available()) {
    String s = Serial.readStringUntil('\n');
    processToken(s);
  }
  delay(5);
}
