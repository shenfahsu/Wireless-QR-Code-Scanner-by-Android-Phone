"""Webcam barcode / QR scanner that types the result into the focused window (the target program).

Keys (click the preview window first): P = pause/resume, Q or Esc = quit.
"""
import argparse
import ctypes
import time
import winsound
from ctypes import wintypes

import cv2
import zxingcpp

REPEAT_GAP = 2.0      # a code must leave the view this long before it is typed again
CONFIRM_READS = 2     # identical reads in a row before accepting (guards 1D misreads)
GS_REPLACEMENT = ""   # replaces the GS1 group separator; change if the target program expects a symbol
WINDOW = "Scanner  [P]ause  [Q]uit"


# ---- keyboard output (Windows SendInput, Unicode so the keyboard layout does not matter)
class KEYBDINPUT(ctypes.Structure):
    _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD),
                ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD),
                ("dwExtraInfo", ctypes.c_size_t)]


class MOUSEINPUT(ctypes.Structure):  # only here to give the union its correct size
    _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG),
                ("mouseData", wintypes.DWORD), ("dwFlags", wintypes.DWORD),
                ("time", wintypes.DWORD), ("dwExtraInfo", ctypes.c_size_t)]


class _UNION(ctypes.Union):
    _fields_ = [("ki", KEYBDINPUT), ("mi", MOUSEINPUT)]


class INPUT(ctypes.Structure):
    _anonymous_ = ("u",)
    _fields_ = [("type", wintypes.DWORD), ("u", _UNION)]


KEYEVENTF_KEYUP, KEYEVENTF_UNICODE, VK_RETURN = 0x0002, 0x0004, 0x0D


def _send(vk, scan, flags):
    event = INPUT(type=1, ki=KEYBDINPUT(vk, scan, flags, 0, 0))
    if ctypes.windll.user32.SendInput(1, ctypes.byref(event), ctypes.sizeof(INPUT)) != 1:
        print("  ! Keystroke blocked. If the target program runs as administrator, run this as administrator too.")
        return False
    return True


def type_text(text, press_enter):
    """Type into the focused window; return False if Windows blocked any keystroke."""
    ok = True
    data = text.encode("utf-16-le")
    for i in range(0, len(data), 2):
        unit = int.from_bytes(data[i:i + 2], "little")
        ok &= _send(0, unit, KEYEVENTF_UNICODE)
        ok &= _send(0, unit, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP)
        time.sleep(0.005)
    if press_enter:
        time.sleep(0.05)
        ok &= _send(VK_RETURN, 0, 0)
        ok &= _send(VK_RETURN, 0, KEYEVENTF_KEYUP)
    return ok


def clean(text):
    """Remove control characters so a code cannot press Tab/Enter in the middle of input."""
    text = text.replace("\x1d", GS_REPLACEMENT)
    return "".join(c for c in text if c.isprintable()).strip()


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--camera", type=int, default=0, help="camera number (0, 1, ...)")
    ap.add_argument("--no-enter", action="store_true", help="do not press Enter after the code")
    ap.add_argument("--test", action="store_true", help="show results only, type nothing")
    args = ap.parse_args()

    cap = cv2.VideoCapture(args.camera, cv2.CAP_DSHOW)
    if not cap.isOpened():
        raise SystemExit(f"Cannot open camera {args.camera}. Try --camera 1.")
    cap.set(cv2.CAP_PROP_FRAME_WIDTH, 1920)
    cap.set(cv2.CAP_PROP_FRAME_HEIGHT, 1080)
    cap.set(cv2.CAP_PROP_AUTOFOCUS, 1)

    cv2.namedWindow(WINDOW, cv2.WINDOW_NORMAL)
    cv2.resizeWindow(WINDOW, 640, 360)
    cv2.setWindowProperty(WINDOW, cv2.WND_PROP_TOPMOST, 1)

    last_seen = {}                # code -> last time it was in view
    candidate, reads = None, 0
    paused = False
    message = "Click the input field, then show a code"

    while True:
        ok, frame = cap.read()
        if not ok:
            print("Camera stopped responding.")
            break
        h, w = frame.shape[:2]
        x0, y0, x1, y1 = w // 6, h // 4, w * 5 // 6, h * 3 // 4
        found = []
        if not paused:
            found = zxingcpp.read_barcodes(frame[y0:y1, x0:x1],
                                           text_mode=zxingcpp.TextMode.Plain)

        codes = {clean(b.text): b.format for b in found}
        codes.pop("", None)
        now = time.monotonic()

        if len(codes) == 1:
            code, fmt = next(iter(codes.items()))
            reads = reads + 1 if code == candidate else 1
            candidate = code
            if reads >= CONFIRM_READS:
                if now - last_seen.get(code, 0) > REPEAT_GAP:
                    print(f"{time.strftime('%H:%M:%S')}  {fmt}  {code}")
                    winsound.Beep(1800, 120)
                    if not args.test:
                        type_text(code, not args.no_enter)
                    message = f"OK: {code}"
                last_seen[code] = time.monotonic()
        else:
            candidate, reads = None, 0
            if len(codes) > 1:
                message = "More than one code in the box - show only one"

        view = frame.copy()
        cv2.rectangle(view, (x0, y0), (x1, y1), (0, 0, 255) if paused else (0, 255, 0), 3)
        status = "PAUSED" if paused else message
        cv2.putText(view, status.encode("ascii", "replace").decode()[:60], (20, 50),
                    cv2.FONT_HERSHEY_SIMPLEX, 1.4, (0, 255, 255), 3)
        cv2.imshow(WINDOW, view)

        key = cv2.waitKey(1) & 0xFF
        if key in (ord("q"), 27) or cv2.getWindowProperty(WINDOW, cv2.WND_PROP_VISIBLE) < 1:
            break
        if key == ord("p"):
            paused = not paused

    cap.release()
    cv2.destroyAllWindows()


if __name__ == "__main__":
    main()
