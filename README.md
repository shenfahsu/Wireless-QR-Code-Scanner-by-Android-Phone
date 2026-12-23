# Wireless QR Code / Barcode Scanner by Android Phone

English | [繁體中文](README.zh-TW.md)

Use an Android phone as a wireless 1D/2D barcode scanner for a Windows program,
**without modifying that program**. The phone decodes the code and sends it over MQTT;
the PC types it into the active window followed by Enter, like a USB scanner.

## System structure

```mermaid
flowchart LR
    subgraph Phone["Android phone"]
        App["Wireless Scanner app<br/>CameraX + ML Kit"]
    end
    subgraph PC["Windows PC (same network)"]
        Broker["Mosquitto<br/>MQTT broker :1883"]
        Bridge["pc/bridge.py"]
        Target["Target program<br/>(active window)"]
    end
    App -- "scanner/scan" --> Broker
    Broker --> Bridge
    Bridge -- "simulated keystrokes + Enter" --> Target
    Bridge -- "scanner/scan/ack" --> Broker
    Broker --> App
```

| Component | Location | Role |
|---|---|---|
| Android app | `android/` | Scans, publishes the value, shows the result |
| MQTT broker | Mosquitto (installed separately) | Relays messages; requires a user name and password |
| PC bridge | `pc/bridge.py` | Subscribes, types the code, replies, writes a log |
| Keyboard output | `scanner.py` | `SendInput` typing used by the bridge |
| Webcam scanner | `scanner.py` | Optional stand-alone alternative using a PC webcam |

## Message flow

1. The app reads a code inside the green frame (the one nearest the centre if there are several).
2. It beeps and publishes to `scanner/scan` with QoS 1, not retained:
   ```json
   {"id": "<uuid>", "code": "<scanned value>"}
   ```
3. The bridge removes control characters, types the value and presses Enter.
4. The bridge replies on `scanner/scan/ack`:
   ```json
   {"id": "<uuid>", "ok": true, "error": ""}
   ```
5. The app shows **OK** in green, or **FAILED** with an error tone (also after 5 seconds without a reply).

Design rules:

- Scans are never queued for later, so old data cannot reach the wrong input field.
- A code must leave the view for 2 seconds before it is sent again.
- Duplicate message ids are typed only once; retained messages are ignored.
- The content of a code is not validated.

## Setup

### 1. PC: MQTT broker

Install [Mosquitto](https://mosquitto.org/download/), then run in an **administrator** PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File pc\setup_mosquitto.ps1 -Dir "C:\Program Files\mosquitto"
```

The script sets the password for user `scanner`, disables anonymous access, opens
port 1883 to the local subnet only and restarts the service.
It replaces `mosquitto.conf` (the first original is kept as `mosquitto.conf.orig`).

`pc/install_mosquitto.ps1` is the unattended variant used on the development PC;
its paths point to `D:\AndroidDev`, so edit them before using it elsewhere.

### 2. PC: bridge

Requires Python 3 on Windows.

```powershell
py -m pip install -r pc\requirements.txt
py pc\bridge.py
```

The first run creates `pc/config.json`:

| Key | Default | Meaning |
|---|---|---|
| `host`, `port` | `127.0.0.1`, `1883` | Broker address |
| `username`, `password` | `scanner`, empty | An empty password is asked for at start |
| `topic` | `scanner/scan` | Must match the app |
| `window_title` | empty | Type only if the active window title contains this text. **Empty means any window.** |
| `press_enter` | `true` | Press Enter after the code |

If the target program runs as administrator, run the bridge as administrator too.

### 3. Phone: app

Build with JDK 17, Android SDK 36 and Gradle 9 (no Gradle wrapper is included):

```powershell
cd android
gradle assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

Android 7.0 or later. In the **Setup** tab enter the PC's IP address, port, user name,
password and topic, press **Save**, then **Test**. Beep duration and volume are
adjustable there; the beep uses the alarm volume.

The phone and the PC must be on the same network.

## Optional: webcam scanner

```powershell
py scanner.py --camera 0 --test
```

Remove `--test` to type into the active window. A camera that can focus at close range is needed
for reliable 1D barcode reading.

## Security notes

- MQTT traffic is **not encrypted**. Use it only on a trusted network.
- Anyone who knows the MQTT password and can reach the broker can type text into the PC.
  Set `window_title` to limit where it goes.
- `pc/config.json` and the logs are excluded from Git.
