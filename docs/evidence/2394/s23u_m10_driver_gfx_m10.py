"""M10 runner for the S23U. Lifts the TOP row (Alpha, y from uiautomator bounds, handle x=90),
drags it to the bottom band and back to the top band, releases at the top: the top row returns to
rank 1, so the list state is the same before every run. framestats written to argv[2]."""
import subprocess, sys, time
import bd, drag23 as d

PKG = bd.PKG
steps = int(sys.argv[1]) if len(sys.argv) > 1 else 30
out = sys.argv[2] if len(sys.argv) > 2 else "/tmp/2397_s23u/m10_run.txt"
top = sys.argv[3] if len(sys.argv) > 3 else "Alpha"
assert bd.focus_ok(), "focus"
for _ in range(5):
    bd.adb("shell", "input", "swipe", "450", "900", "450", "1700", "350"); time.sleep(0.9)
x = bd.dump()
a = d.row_y(x, top)
assert a, top + " not on screen"
y0 = a[0]
bd.adb("shell", "dumpsys", "gfxinfo", PKG, "reset")
d.mev("DOWN", d.HANDLE_X, y0); time.sleep(1.2)
for i in range(1, steps + 1):
    d.mev("MOVE", d.HANDLE_X, int(y0 + (2171 - y0) * i / steps)); time.sleep(0.03)
time.sleep(1.5)
for i in range(1, steps + 1):
    d.mev("MOVE", d.HANDLE_X, int(2171 + (193 - 2171) * i / steps)); time.sleep(0.03)
time.sleep(1.5)
d.mev("UP", d.HANDLE_X, 193); time.sleep(1.0)
txt = bd.adb("shell", "dumpsys", "gfxinfo", PKG, "framestats")
open(out, "w").write(txt)
print("saved", out, len(txt), "y0", y0, flush=True)
