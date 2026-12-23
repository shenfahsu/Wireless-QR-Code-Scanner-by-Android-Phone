# 用 Android 手機當無線 QR Code／條碼掃描器

[English](README.md) | 繁體中文

把 Android 手機當成無線的一維／二維條碼掃描器，供 Windows 程式輸入資料，
**不需要修改原本的程式**。手機負責解碼，透過 MQTT 傳到電腦；
電腦端把內容打進目前的作用中視窗，再按 Enter，效果和 USB 掃描槍相同。

## 系統架構

```mermaid
flowchart LR
    subgraph Phone["Android 手機"]
        App["Wireless Scanner App<br/>CameraX + ML Kit"]
    end
    subgraph PC["Windows 電腦（同一網路）"]
        Broker["Mosquitto<br/>MQTT Broker :1883"]
        Bridge["pc/bridge.py"]
        Target["目標程式<br/>（作用中視窗）"]
    end
    App -- "scanner/scan" --> Broker
    Broker --> Bridge
    Bridge -- "模擬鍵盤輸入 + Enter" --> Target
    Bridge -- "scanner/scan/ack" --> Broker
    Broker --> App
```

| 元件 | 位置 | 功能 |
|---|---|---|
| Android App | `android/` | 掃描、發佈內容、顯示結果 |
| MQTT Broker | Mosquitto（另外安裝） | 轉送訊息，需要帳號密碼 |
| 電腦端橋接程式 | `pc/bridge.py` | 訂閱、輸入條碼內容、回覆、寫紀錄 |
| 鍵盤輸出 | `scanner.py` | 橋接程式使用的 `SendInput` 輸入功能 |
| Webcam 掃描器 | `scanner.py` | 選用：用電腦 webcam 掃描的獨立做法 |

## 訊息流程

1. App 讀取綠色框內的條碼（框內有多個時，取最靠近中心的那一個）。
2. 嗶一聲，以 QoS 1、不保留（not retained）的方式發佈到 `scanner/scan`：
   ```json
   {"id": "<uuid>", "code": "<掃到的內容>"}
   ```
3. 橋接程式移除控制字元，輸入內容並按 Enter。
4. 橋接程式回覆到 `scanner/scan/ack`：
   ```json
   {"id": "<uuid>", "ok": true, "error": ""}
   ```
5. App 顯示綠色 **OK**；失敗時顯示 **FAILED** 並發出錯誤音（5 秒沒有回覆也算失敗）。

設計原則：

- 掃描資料不會暫存補送，避免舊資料跑進錯誤的欄位。
- 同一個條碼要移出畫面 2 秒，才會再送一次。
- 訊息編號重複時只輸入一次；忽略 retained 訊息。
- 不檢查條碼內容。

## 安裝

### 1. 電腦：MQTT Broker

先安裝 [Mosquitto](https://mosquitto.org/download/)，再用**系統管理員** PowerShell 執行：

```powershell
powershell -ExecutionPolicy Bypass -File pc\setup_mosquitto.ps1 -Dir "C:\Program Files\mosquitto"
```

此腳本會設定使用者 `scanner` 的密碼、停用匿名連線、只對同網段開放 port 1883，
並重新啟動服務。它會覆寫 `mosquitto.conf`（最初的版本保留為 `mosquitto.conf.orig`）。

`pc/install_mosquitto.ps1` 是開發電腦使用的自動安裝版本，裡面的路徑指向
`D:\AndroidDev`，在其他電腦使用前請先修改。

### 2. 電腦：橋接程式

需要 Windows 版的 Python 3。

```powershell
py -m pip install -r pc\requirements.txt
py pc\bridge.py
```

第一次執行會產生 `pc/config.json`：

| 設定項 | 預設值 | 說明 |
|---|---|---|
| `host`、`port` | `127.0.0.1`、`1883` | Broker 位址 |
| `username`、`password` | `scanner`、空白 | 密碼空白時，啟動時會詢問 |
| `topic` | `scanner/scan` | 必須和 App 一致 |
| `window_title` | 空白 | 只有作用中視窗的標題含有此文字才輸入。**空白代表任何視窗都會輸入。** |
| `press_enter` | `true` | 輸入後按 Enter |

如果目標程式以系統管理員身分執行，橋接程式也要用系統管理員身分執行。

### 3. 手機：App

用 JDK 17、Android SDK 36、Gradle 9 建置（專案不含 Gradle Wrapper）：

```powershell
cd android
gradle assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

支援 Android 7.0 以上。在 **Setup** 分頁填入電腦 IP、port、帳號、密碼和 topic，
按 **Save**，再按 **Test**。嗶聲長度和音量也在這裡調整；嗶聲使用鬧鐘音量。

手機和電腦必須在同一個網路。

## 選用：Webcam 掃描器

```powershell
py scanner.py --camera 0 --test
```

拿掉 `--test` 就會打進作用中視窗。要穩定讀取一維條碼，需要能近距離對焦的鏡頭。

## 安全注意事項

- MQTT 傳輸**沒有加密**，請只在可信任的網路使用。
- 知道 MQTT 密碼又連得到 Broker 的人，就能對電腦輸入文字。
  請設定 `window_title` 限制輸入目標。
- `pc/config.json` 和紀錄檔已排除在 Git 之外。
