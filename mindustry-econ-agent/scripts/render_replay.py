#!/usr/bin/env python3
"""Renders a recording made by econ.mod.Replay (terrain.bin + frames.txt) to an MP4.

The headless engine has no renderer, so this is a schematic drawing of the engine's *real* state (every
building, belt direction, stock and builder position comes from the running game), not Mindustry's own art.

usage: render_replay.py <recording dir> <out.mp4> [fps]
"""
import struct, subprocess, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont

rec, out = sys.argv[1], sys.argv[2]
fps = int(sys.argv[3]) if len(sys.argv) > 3 else 30
W, H, MAPW = 1280, 720, 1000

# ---------------------------------------------------------------- parse
with open(rec + "/terrain.bin", "rb") as f:
    tw, th = struct.unpack(">ii", f.read(8))
    raw = np.frombuffer(f.read(), dtype=">u4").reshape(th, tw)
terrain = np.stack([(raw >> 24) & 255, (raw >> 16) & 255, (raw >> 8) & 255], -1).astype(np.uint8)   # RGBA8888 -> RGB, y up
terrain[(terrain.sum(-1) == 0)] = (30, 36, 46)      # the headless engine never loads floor textures, so floors come back black

res, mapname, sites, frames = [], "", {}, []
cur = None
for line in open(rec + "/frames.txt"):
    line = line.rstrip("\n")
    if line.startswith("R "): res = line.split()[1:]
    elif line.startswith("M "): mapname = line.split()[1]
    elif line.startswith("S "): _, i, item = line.split(); sites[int(i)] = item
    elif line.startswith("F "):
        head, items, flight = line.split("|")
        p = head.split()
        cur = dict(t=float(p[1]), value=float(p[2]), cap=int(p[3]), bx=float(p[4]), by=float(p[5]),
                   items=[int(x) for x in items.split()], flight=flight.strip(), events=[], add=[], rem=[])
        frames.append(cur)
    elif line.startswith("E "): cur["events"].append(line[2:])
    elif line.startswith("+ "):
        p = line[2:].split()
        cur["add"].append((int(p[0]), int(p[1]), int(p[2]), p[3], int(p[4]), p[5] if len(p) > 5 else ""))
    elif line.startswith("- "):
        p = line[2:].split(); cur["rem"].append((int(p[0]), int(p[1]), int(p[2])))

# ---------------------------------------------------------------- view box
SKIP = {"world-processor", "world-message", "world-cell"}
xs, ys = [], []
for fr in frames:
    for bx, by, n, name, *_ in fr["add"]:
        if name in SKIP: continue                                  # map-scripting blocks parked in a corner would blow up the view box
        xs += [bx, bx + n]; ys += [by, by + n]
x0, x1, y0, y1 = min(xs) - 5, max(xs) + 5, min(ys) - 5, max(ys) + 5
bw, bh = x1 - x0, y1 - y0
S = max(3, int(min(MAPW / bw, H / bh)))
ox, oy = (MAPW - bw * S) // 2, (H - bh * S) // 2           # centre the map in its panel

def px(x, y): return ox + (x - x0) * S, oy + (y1 - y) * S         # tile corner (bottom-left of tile x,y) in image coords, y flipped
def box(bx, by, n):
    a, b = px(bx, by + n)                                         # top-left of the footprint
    return a, b, a + n * S - 1, b + n * S - 1

tview = terrain[y0:y1, x0:x1][::-1]                              # crop, flip to image orientation
base = Image.fromarray(np.kron(tview, np.ones((S, S, 1), dtype=np.uint8)))
canvas = Image.new("RGB", (W, H), (14, 15, 20))
canvas.paste(base, (ox, oy))
terr_full = canvas.copy()
d = ImageDraw.Draw(canvas, "RGBA")

# ---------------------------------------------------------------- drawing
ORE = {"copper": (214, 132, 70), "lead": (132, 118, 178), "sand": (226, 204, 128), "coal": (84, 84, 92),
       "titanium": (110, 190, 214), "scrap": (160, 160, 160)}
ITEMCOL = {"copper": (214, 132, 70), "lead": (132, 118, 178), "sand": (226, 204, 128), "coal": (96, 96, 106), "titanium": (110, 190, 214),
           "graphite": (170, 170, 180), "silicon": (120, 220, 160), "scrap": (160, 160, 160), "metaglass": (150, 220, 230)}
DIRS = [(1, 0), (0, -1), (-1, 0), (0, 1)]                        # rot 0..3 in image axes (rot 1 = up the map = up the image)
DIRS = [(1, 0), (0, -1), (-1, 0), (0, 1)]
DIRS = {0: (1, 0), 1: (0, -1), 2: (-1, 0), 3: (0, 1)}

def arrow(a, b, c, dd, rot, col):
    cx, cy = (a + c) / 2, (b + dd) / 2
    ux, uy = DIRS[rot]; vx, vy = -uy, ux
    k = S * 0.34
    tip = (cx + ux * k, cy + uy * k); l = (cx - ux * k * 0.7 + vx * k * 0.8, cy - uy * k * 0.7 + vy * k * 0.8)
    r = (cx - ux * k * 0.7 - vx * k * 0.8, cy - uy * k * 0.7 - vy * k * 0.8)
    d.polygon([tip, l, r], fill=col)

def draw_block(bx, by, n, name, rot, extra):
    if name in SKIP: return
    a, b, c, dd = box(bx, by, n)
    if name.startswith("construct:"):
        d.rectangle((a, b, c, dd), fill=(255, 220, 90, 70), outline=(255, 220, 90, 255))
        return
    if name == "conveyor":
        d.rectangle((a, b, c, dd), fill=(44, 44, 52)); arrow(a, b, c, dd, rot, (205, 205, 210))
    elif name == "titanium-conveyor":
        d.rectangle((a, b, c, dd), fill=(34, 52, 74)); arrow(a, b, c, dd, rot, (110, 200, 255))
    elif name == "junction":
        d.rectangle((a, b, c, dd), fill=(66, 66, 78)); m = (a + c) / 2; n2 = (b + dd) / 2
        d.line((a, n2, c, n2), fill=(200, 200, 210), width=1); d.line((m, b, m, dd), fill=(200, 200, 210), width=1)
    elif name == "bridge-conveyor":
        d.rectangle((a, b, c, dd), fill=(86, 54, 120)); d.ellipse((a + S * .25, b + S * .25, c - S * .25, dd - S * .25), fill=(210, 170, 255))
    elif name in ("mechanical-drill", "pneumatic-drill"):
        col = ORE.get(extra, (180, 180, 180))
        if name == "pneumatic-drill":
            d.rectangle((a, b, c, dd), fill=tuple(min(255, int(v * 1.12) + 20) for v in col), outline=(255, 255, 255))
            d.rectangle((a + S * .55, b + S * .55, c - S * .55, dd - S * .55), fill=(255, 255, 255, 200))
        else:
            d.rectangle((a, b, c, dd), fill=tuple(int(v * .78) for v in col), outline=(28, 28, 34))
    elif name == "silicon-smelter":
        d.rectangle((a, b, c, dd), fill=(120, 220, 160), outline=(255, 255, 255)); d.rectangle((a + S * .5, b + S * .5, c - S * .5, dd - S * .5), fill=(30, 90, 60))
    elif name == "graphite-press":
        d.rectangle((a, b, c, dd), fill=(150, 150, 160), outline=(30, 30, 36))
    elif name == "combustion-generator":
        d.rectangle((a, b, c, dd), fill=(240, 130, 50), outline=(255, 255, 255))
    elif name == "unloader":
        d.rectangle((a, b, c, dd), fill=(250, 220, 70), outline=(30, 30, 36))
    elif name.startswith("core-"):
        d.rectangle((a, b, c, dd), fill=(255, 196, 64) if name == "core-shard" else (255, 150, 40), outline=(255, 255, 255), width=2)
        d.rectangle((a + S * .8, b + S * .8, c - S * .8, dd - S * .8), fill=(70, 50, 20))
    else:
        d.rectangle((a, b, c, dd), fill=(160, 160, 170), outline=(30, 30, 36))

def erase(bx, by, n):
    a, b, c, dd = box(bx, by, n)
    canvas.paste(terr_full.crop((a, b, c + 1, dd + 1)), (a, b))

# ---------------------------------------------------------------- HUD
def font(sz, bold=False):
    for p in (("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"),):
        try: return ImageFont.truetype(p, sz)
        except OSError: pass
    return ImageFont.load_default()
F10, F12, F14, F18, F22 = font(10), font(12), font(14), font(18, True), font(22, True)
NAME = {"DRILL": "drill", "UPGRADE": "pneumatic upgrade", "TIBELT": "titanium belts", "PLANT": "silicon smelter module", "COREUP": "FOUNDATION core"}

def label(txt):                       # "DRILL 3" -> "drill (lead field)"
    if not txt: return "waiting for resources"
    k, i = txt.split()
    if k == "PLANT": return NAME[k]
    if k == "COREUP": return NAME[k] + " (3000 Cu, 3000 Pb, 2000 Si)"
    return f"{NAME.get(k, k)} ({sites.get(int(i), '?')} field)"

def hud(img, fr, log, series):
    dd = ImageDraw.Draw(img, "RGBA")
    x = MAPW + 14
    dd.rectangle((MAPW, 0, W, H), fill=(22, 24, 32))
    dd.text((x, 12), "Economy agent", font=F22, fill=(255, 255, 255))
    dd.text((x, 40), "full action set, anytime planner", font=F10, fill=(150, 160, 175))
    dd.text((x, 54), "50 ms per decision (2 s for the first)", font=F10, fill=(150, 160, 175))
    dd.text((x, 82), f"t = {fr['t']:6.0f} s", font=F18, fill=(255, 255, 255))
    dd.text((x + 130, 86), f"value {fr['value']:,.0f}", font=F12, fill=(190, 200, 215))
    core = "Foundation" if fr["cap"] > 4000 else "Shard"
    dd.text((x, 112), f"core: {core}   cap {fr['cap']}", font=F12, fill=(255, 196, 64) if fr["cap"] <= 4000 else (255, 150, 40))
    y = 138
    for i, r in enumerate(res):
        n = fr["items"][i]
        if r in ("scrap", "metaglass") and n == 0: continue
        col = ITEMCOL.get(r, (180, 180, 180))
        dd.text((x, y), r, font=F12, fill=(205, 210, 220)); dd.text((x + 250 - dd.textlength(str(n), font=F12), y), str(n), font=F12, fill=(255, 255, 255))
        dd.rectangle((x, y + 17, x + 250, y + 23), fill=(48, 52, 64))
        dd.rectangle((x, y + 17, x + 250 * min(1, n / fr["cap"]), y + 23), fill=col)
        y += 34
    y += 4
    dd.text((x, y), "builder is working on", font=F10, fill=(150, 160, 175))
    busy = fr["flight"] != ""
    dd.text((x, y + 14), label(fr["flight"]), font=F12, fill=(255, 225, 120) if busy else (150, 160, 175)); y += 40
    dd.text((x, y), "completed", font=F10, fill=(150, 160, 175)); y += 14
    for e in log[-6:][::-1]:
        t, kind, idx = e
        s = label(f"{kind} {idx}") if kind in NAME else f"{kind} {idx}"
        dd.text((x, y), f"{t:6.0f} s  {s}", font=F10, fill=(200, 205, 215)); y += 13
    ly = H - 186
    for i, (txt, col) in enumerate([("belt", (205, 205, 210)), ("titanium belt", (110, 200, 255)), ("pneumatic drill", (255, 255, 255)),
                                    ("smelter module", (120, 220, 160)), ("under construction", (255, 220, 90))]):
        dd.rectangle((x, ly + i * 13 + 2, x + 8, ly + i * 13 + 10), fill=col)
        dd.text((x + 14, ly + i * 13), txt, font=F10, fill=(170, 178, 192))
    # value sparkline
    cx0, cy0, cx1, cy1 = x, H - 92, x + 250, H - 20
    dd.text((x, cy0 - 16), "stock value over time", font=F10, fill=(150, 160, 175))
    dd.rectangle((cx0, cy0, cx1, cy1), outline=(60, 66, 80))
    vmax = max(v for _, v in SERIES) * 1.05; tmax = SERIES[-1][0]
    pts = [(cx0 + (t / tmax) * (cx1 - cx0), cy1 - (v / vmax) * (cy1 - cy0)) for t, v in series]
    if len(pts) > 1: dd.line(pts, fill=(110, 220, 255), width=2)
    dd.text((x, H - 14), "schematic of real engine state", font=F10, fill=(110, 120, 135))

SERIES = [(f["t"], f["value"]) for f in frames]

# ---------------------------------------------------------------- video
ff = subprocess.Popen(["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(fps), "-i", "-",
                       "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20", "-preset", "medium", "-movflags", "+faststart", out], stdin=subprocess.PIPE)
def active(fr): return bool(fr["add"] or fr["rem"] or fr["flight"])
act = [active(f) for f in frames]
keep = [any(act[max(0, i - 2): i + 3]) or i % 10 == 0 or i == len(frames) - 1 for i in range(len(frames))]
log, series, last_kept = [], [], None
for k, fr in enumerate(frames):
    for r in fr["rem"]: erase(*r)
    for a in fr["add"]: draw_block(*a)
    for e in fr["events"]:
        p = e.split()
        try: log.append((float(p[0]), p[2], p[3]))
        except (ValueError, IndexError): pass
    series.append((fr["t"], fr["value"]))
    if not keep[k]: continue
    skipped = last_kept is not None and fr["t"] - last_kept > 3
    last_kept = fr["t"]
    img = canvas.copy()
    di = ImageDraw.Draw(img, "RGBA")
    if fr["bx"] >= 0:                                              # builder
        bxp, byp = px(fr["bx"], fr["by"])
        di.ellipse((bxp - 7, byp - 7, bxp + 7, byp + 7), outline=(90, 240, 255), width=2); di.ellipse((bxp - 2, byp - 2, bxp + 2, byp + 2), fill=(90, 240, 255))
    di.rectangle((8, 8, 330, 52), fill=(0, 0, 0, 150))
    di.text((14, 12), mapname.split("/")[-1], font=F14, fill=(255, 255, 255))
    di.text((14, 32), "engine run, mid-game start loadout", font=F10, fill=(190, 200, 215))
    hud(img, fr, log, series)
    if skipped:
        di.rectangle((8, 56, 330, 78), fill=(0, 0, 0, 150)); di.text((14, 60), ">> fast-forward: nothing to build yet, waiting for resources", font=F10, fill=(255, 225, 120))
    ff.stdin.write(img.tobytes())
for _ in range(fps * 2): ff.stdin.write(img.tobytes())            # hold the last frame for 2 s
ff.stdin.close(); ff.wait()
print("wrote", out, sum(keep), "of", len(frames), "frames, scale", S)
