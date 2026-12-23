"""Receive scans from the phone over MQTT and type them into the target program.

Settings are in config.json next to this file (created on first run).
"""
import collections
import ctypes
import getpass
import json
import sys
import time
from pathlib import Path

import paho.mqtt.client as mqtt

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from scanner import clean, type_text  # noqa: E402

DEFAULTS = {"host": "127.0.0.1", "port": 1883, "username": "scanner", "password": "",
            "topic": "scanner/scan", "window_title": "", "press_enter": True}
LOG = HERE / "scans.log"


def load_config():
    path = HERE / "config.json"
    if not path.exists():
        path.write_text(json.dumps(DEFAULTS, indent=2), encoding="utf-8")
    return {**DEFAULTS, **json.loads(path.read_text(encoding="utf-8-sig"))}


def foreground_title():
    user32 = ctypes.windll.user32
    buffer = ctypes.create_unicode_buffer(512)
    user32.GetWindowTextW(user32.GetForegroundWindow(), buffer, 512)
    return buffer.value


def handle(code, config):
    """Type one code. Returns an error message, or "" on success."""
    text = clean(code)
    if not text:
        return "Empty code"
    wanted = config["window_title"]
    if wanted and wanted.lower() not in foreground_title().lower():
        return f"The target window is not active"
    return "" if type_text(text, config["press_enter"]) else "Windows blocked the keystrokes"


def main():
    config = load_config()
    if config["username"] and not config["password"]:
        config["password"] = getpass.getpass(f"MQTT password for {config['username']}: ")
    topic = config["topic"]
    seen = collections.deque(maxlen=200)  # message ids already typed

    def on_connect(client, userdata, flags, reason, properties):
        if reason.is_failure:
            print(f"Broker refused the connection: {reason}")
            return
        client.subscribe(topic, qos=1)
        print(f"Ready. Listening on '{topic}'. Click the input field, then scan.")

    def on_message(client, userdata, message):
        if message.retain:
            return  # never replay an old scan
        try:
            data = json.loads(message.payload.decode("utf-8"))
            msg_id, code = str(data["id"]), str(data["code"])
        except (ValueError, KeyError, TypeError):
            print("Ignored a message that is not a scan.")
            return
        if msg_id in seen:
            return
        seen.append(msg_id)
        error = handle(code, config)
        line = f"{time.strftime('%Y-%m-%d %H:%M:%S')}\t{error or 'OK'}\t{code!r}"
        print(line)
        with LOG.open("a", encoding="utf-8") as log:
            log.write(line + "\n")
        reply = {"id": msg_id, "ok": not error, "error": error}
        client.publish(topic + "/ack", json.dumps(reply), qos=1)

    client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2)
    if config["username"]:
        client.username_pw_set(config["username"], config["password"])
    client.on_connect = on_connect
    client.on_message = on_message
    client.connect_async(config["host"], int(config["port"]))
    try:
        client.loop_forever(retry_first_connection=True)
    except KeyboardInterrupt:
        client.disconnect()


if __name__ == "__main__":
    main()
