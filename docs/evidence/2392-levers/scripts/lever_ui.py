#!/usr/bin/env python3
"""UI helpers for the #2392 memory-lever measurement (debug package only).

Every tap is preceded by a focus check on ai.jandal.assistant.debug. Taps are coordinates
read from the live uiautomator dump, never guessed. No screen-off, no stay-on or timeout changes.
"""
import re
import sys
import time

sys.path.insert(0, __file__.rsplit("/", 1)[0])
import run_turns as r  # noqa: E402

PKG = r.PKG


def _nodes(xml):
    out = []
    for m in re.finditer(r"<node [^>]*>", xml):
        n = m.group(0)
        t = re.search(r"""\stext=(?:"([^"]*)"|'([^']*)')""", n)
        d = re.search(r"""content-desc=(?:"([^"]*)"|'([^']*)')""", n)
        b = re.search(r"""bounds=["']\[(\d+),(\d+)\]\[(\d+),(\d+)\]["']""", n)
        text = html_unescape((t.group(1) or t.group(2) or "") if t else "")
        desc = html_unescape((d.group(1) or d.group(2) or "") if d else "")
        if b:
            x1, y1, x2, y2 = map(int, b.groups())
            out.append({"text": text, "desc": desc, "x": (x1 + x2) // 2, "y": (y1 + y2) // 2,
                        "clickable": "clickable='true'" in n or 'clickable="true"' in n})
    return out


def html_unescape(s):
    import html
    return html.unescape(s)


def dump(serial):
    return r.ui_dump_xml(serial)


def tap_xy(serial, x, y):
    if not r.focus_is_jandal(serial):
        raise RuntimeError("focus not on debug app; refusing to tap")
    r.shell(serial, f"input tap {x} {y}")
    time.sleep(1.5)


def tap_text(serial, text, timeout_s=20):
    """Tap the centre of the first node whose text or content-desc equals `text`."""
    deadline = time.time() + timeout_s
    while time.time() < deadline:
        for n in _nodes(dump(serial)):
            if n["text"] == text or n["desc"] == text:
                tap_xy(serial, n["x"], n["y"])
                return True
        time.sleep(1)
    raise RuntimeError(f"no node with text {text!r}")


def texts(serial):
    return [n["text"] for n in _nodes(dump(serial)) if n["text"]]


def find_nodes(serial, pred):
    return [n for n in _nodes(dump(serial)) if pred(n)]


def back(serial):
    r.shell(serial, "input keyevent KEYCODE_BACK")
    time.sleep(1.5)
