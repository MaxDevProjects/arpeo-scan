"""Tablatures de synthèse, avec leurs réponses, pour entraîner le lecteur de tablatures.

    python generate.py dossier 88000 [première graine]    écrit les exemples, en quatre processus
    python generate.py --look 500                         dessine six exemples et leurs réponses dans look.png

L'unité est l'interligne. Une image finale a 20 points par interligne et 280 de haut, la corde i à y = 88 + 20 i ;
chaque colonne de 4 points a sa réponse. Dans tout le fichier, r est le générateur aléatoire et U vaut un interligne,
en points, sur le dessin à double échelle.
"""

import cv2
import math
import multiprocessing
import os
import subprocess
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFont

S = 20
K = 2
U = S * K
TOP = 88
H = 280
COL = 4
WIDTH = 1280
FONTS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fonts")
MUSIC = os.path.join(FONTS, "Bravura.otf")
FETA = os.path.join(FONTS, "emmentaler-20.otf")
KEYS = ("bar", "time", "up", "updot", "uptup", "down", "downdot", "downtup", "rest", "restdot")
BAD = (
    "Symbol",
    "Dingbat",
    "Emoji",
    "Z003",
    "Standard Sym",
    "Humor",
    "Emmentaler",
    "Math",
    "CJK",
    "OpenSymbol",
    "Unifont",
    "D050",
    "Awesome",
)


def fonts():
    out = subprocess.run(["fc-list", ":lang=en", "file", "family", "spacing"], capture_output=True, text=True).stdout
    prop, mono = [], []
    for l in sorted(set(out.splitlines())):
        f, _, r = l.partition(":")
        if any(b.lower() in l.lower() for b in BAD) or not f.endswith((".ttf", ".otf", ".t1", ".ttc")) or f.endswith(".t1"):
            continue
        (mono if "spacing=100" in r or "Mono" in r or "Courier" in r or "Cursor" in r else prop).append(f)
    return prop, mono


PROP, MONO = fonts()
_c = {}


def font(p, s):
    k = (p, max(4, int(round(s))))
    if k not in _c:
        if len(_c) > 4000:
            _c.clear()
        _c[k] = ImageFont.truetype(p, k[1])
    return _c[k]


NOTE = {2: 2.0, 3: 1.0, 4: 0.5, 5: 0.25, 6: 0.125}
TIMES = ["2/4", "3/4", "4/4", "5/4", "6/4", "7/4", "3/8", "5/8", "6/8", "7/8", "9/8", "12/8", "2/2", "3/2", "C", "C|"]
BARS = dict(bar=1, double=2, end=3, start=4, stop=5, both=6)


class Page:
    """Une bande de tablature et ce que porte chaque colonne : fret (case + 1 par corde), par (entre parenthèses) et cols."""

    def __init__(s, rng, w):
        s.r = rng
        s.w = w
        s.im = Image.new("L", (int(w * U), H * K), 255)
        s.d = ImageDraw.Draw(s.im)
        n = int(w * S / COL)
        s.n = n
        s.fret = np.zeros((6, n), np.uint8)
        s.par = np.zeros((6, n), np.uint8)
        s.cols = {k: np.zeros(n, np.uint8) for k in KEYS}

    def y(s, i):
        return (TOP / S + i) * U

    def line(s, x0, y0, x1, y1, t, ink=0):
        s.d.line([x0 * U, y0, x1 * U, y1], fill=int(ink), width=max(1, int(round(t * U))))

    def box(s, x0, y0, x1, y1, ink=0):
        s.d.rectangle([x0 * U, y0, x1 * U, y1], fill=int(ink))

    def text(s, x, y, t, f, ink=0, anchor="mm", bg=None, pad=(0, 0)):
        b = s.d.textbbox((x * U, y), t, font=f, anchor=anchor)
        if bg is not None:
            s.d.rectangle([b[0] - pad[0], b[1] - pad[1], b[2] + pad[0], b[3] + pad[1]], fill=bg)
        s.d.text((x * U, y), t, font=f, fill=int(ink), anchor=anchor)
        return b

    def glyph(s, x, y, code, ss, ink=0, anchor="ls"):
        s.d.text((x * U, y), chr(code), font=font(MUSIC, 4 * ss * U), fill=int(ink), anchor=anchor)

    def mark(s, a, x, v, h=1):
        c = int(x * S / COL)
        for q in range(c - h, c + h + 1):
            if 0 <= q < s.n:
                a[q] = v

    def arc(s, x0, x1, y, up, t):
        h = min(1.1, 0.25 + 0.12 * (x1 - x0)) * U * (-1 if up else 1)
        pts = [(x0 * U + (x1 - x0) * U * k / 12, y + h * 4 * (k / 12) * (1 - k / 12)) for k in range(13)]
        s.d.line(pts, fill=0, width=max(1, int(t * U)))


def pick(r, xs, p=None):
    return xs[r.choice(len(xs), p=None if p is None else np.array(p) / np.sum(p))]


def frets(r):
    base = pick(r, [0, 1, 2, 3, 5, 7, 9, 10, 12, 14, 17, 19], [5, 2, 2, 2, 3, 3, 2, 2, 3, 2, 1, 1])
    n = pick(r, [1, 2, 3, 4, 5, 6], [10, 4, 3, 2, 1.2, 1.5])
    if r.random() < 0.6:
        a = r.integers(0, 7 - n)
        ss = list(range(a, a + n))
    else:
        ss = sorted(r.choice(6, n, replace=False))
    out = {}
    for i in ss:
        out[int(i)] = (
            0
            if r.random() < 0.12
            else (25 if r.random() < 0.04 else int(min(24, base + r.integers(0, 5))) if r.random() < 0.85 else int(r.integers(0, 25)))
        )
    return out


def beat(r):
    """valeurs d'un temps ou deux : (valeur, points, triolet)"""
    return pick(
        r,
        [
            [(3, 0, 0)],
            [(4, 0, 0)] * 2,
            [(5, 0, 0)] * 4,
            [(4, 0, 0), (5, 0, 0), (5, 0, 0)],
            [(5, 0, 0), (5, 0, 0), (4, 0, 0)],
            [(4, 1, 0), (5, 0, 0)],
            [(4, 0, 1)] * 3,
            [(2, 0, 0)],
            [(2, 1, 0)],
            [(3, 1, 0), (4, 0, 0)],
            [(5, 0, 1)] * 6,
            [(6, 0, 0)] * 4 + [(4, 0, 0)],
            [(4, 0, 0)] * 4,
            [(5, 0, 0), (4, 0, 0), (5, 0, 0)],
            [(1, 0, 0)],
            [(6, 0, 0)] * 8,
            [(4, 0, 0), (3, 0, 0), (4, 0, 0)],
        ],
        [9, 9, 8, 3, 3, 3, 4, 4, 1.5, 3, 2, 1, 5, 1.5, 1.2, 0.7, 1.5],
    )


def ticks(v):
    q = 4.0 / 2 ** (v[0] - 1)
    q *= 1.5 if v[1] else 1
    return q * 2 / 3 if v[2] else q


def engraved(r, w):
    p = Page(r, w)
    lt = r.uniform(0.035, 0.13)
    li = pick(r, [0, 0, 0, 60, 110, 150])
    ink = pick(r, [0, 0, 0, 30])
    fp = pick(r, PROP if r.random() < 0.9 else MONO)
    fs = r.uniform(0.95, 1.5)
    # hauteur des chiffres entre 0,72 et 1,12 interligne
    hgt = r.uniform(0.72, 1.12)
    f = font(fp, 60)
    b = f.getbbox("8", anchor="ls")
    f = font(fp, 60 * hgt * U / max(1, -b[1]))
    wid = f.getlength("8") / U
    bgm = pick(r, ["box", "tight", "none"], [5, 3, 1.6])
    dy = r.uniform(-0.07, 0.07) * U
    circled = r.random() < 0.05
    yb = None
    if r.random() < 0.45:  # portée au-dessus
        sp = r.uniform(0.55, 0.85)
        yb = p.y(0) - r.uniform(1.6, 4.2) * U
        conn = r.random() < 0.6
        down = r.random() < 0.15
        for k in range(5):
            p.line(0, yb - k * sp * U, w, yb - k * sp * U, lt)
        x = 0.0
        while x < w:
            yy = yb - r.integers(-5, 8) * sp * U / 2
            p.glyph(x, yy, pick(r, [0xE0A4, 0xE0A4, 0xE0A3, 0xE0A2]), sp)
            u = r.random() < 0.5
            xs = x + (1.18 * sp if u else 0.05)
            if r.random() < 0.9:
                p.line(xs, yy, xs, yy - (3.5 if u else -3.5) * sp * U, 0.08)
            if yy > yb + sp * U * 0.8:
                for q in range(1, int((yy - yb) / (sp * U) + 0.1) + 1):
                    p.line(x - 0.3 * sp, yb + q * sp * U, x + 1.5 * sp, yb + q * sp * U, lt)
            if r.random() < 0.25:
                yt = yy - r.uniform(2, 4) * sp * U * (1 if r.random() < 0.6 else -1)
                xe = x + r.uniform(1.5, 6)
                for q in range(r.integers(1, 4)):
                    p.d.line(
                        [x * U, yt + q * 0.75 * sp * U, xe * U, yt + q * 0.75 * sp * U + r.uniform(-0.4, 0.4) * U],
                        fill=0,
                        width=int(0.5 * sp * U),
                    )
            x += r.uniform(1.2, 5)
    x0 = r.uniform(-3, 0.2) if r.random() < 0.5 else -1.0
    x1 = w + 1 if r.random() < 0.8 else w - r.uniform(0.5, 8)
    for i in range(6):
        p.line(x0, p.y(i), x1, p.y(i), lt, li)
    fst = font(pick(r, PROP), r.uniform(0.8, 1.3) * U)
    fit = font(pick(r, PROP), r.uniform(0.7, 1.2) * U)

    def bar(x, kind):
        t = r.uniform(0.06, 0.12)
        a, b = p.y(0), p.y(5)
        if yb is not None and conn:
            a = 0
        if yb is not None and down:
            b = p.im.height

        def dots(xx):
            q = 0.13 if r.random() < 0.7 else 0.18
            for yy in ((1.5, 3.5) if r.random() < 0.75 else (0.5 + 1, 4 - 0.5)):
                p.d.ellipse([(xx - q) * U, p.y(yy) - q * U, (xx + q) * U, p.y(yy) + q * U], fill=0)

        k = r.uniform(0.25, 0.5)
        g = r.uniform(0.2, 0.45)
        if yb is not None and not conn:
            p.line(x, yb - 4 * sp * U, x, yb, t if kind not in ("end", "stop") else k)
        if kind == "bar":
            p.line(x, a, x, b, t)
        elif kind == "double":
            p.line(x - g / 2, a, x - g / 2, b, t)
            p.line(x + g / 2, a, x + g / 2, b, t)
        elif kind == "end":
            p.line(x - g - k / 2, a, x - g - k / 2, b, t)
            p.box(x - k / 2, a, x + k / 2, b)
        elif kind == "start":
            p.box(x - k / 2, a, x + k / 2, b)
            p.line(x + k / 2 + g, a, x + k / 2 + g, b, t)
            dots(x + k / 2 + g + r.uniform(0.35, 0.6))
        elif kind == "stop":
            p.box(x - k / 2, a, x + k / 2, b)
            p.line(x - k / 2 - g, a, x - k / 2 - g, b, t)
            dots(x - k / 2 - g - r.uniform(0.35, 0.6))
        else:
            p.box(x - k / 2, a, x + k / 2, b)
            p.line(x - k / 2 - g, a, x - k / 2 - g, b, t)
            p.line(x + k / 2 + g, a, x + k / 2 + g, b, t)
            dots(x - k / 2 - g - 0.45)
            dots(x + k / 2 + g + 0.45)
        p.mark(p.cols["bar"], x, BARS[kind])

    x = max(x0, 0) + 0.3
    if x0 > 0 or r.random() < 0.35:
        if x0 > 0 and r.random() < 0.7:
            p.line(x0, 0 if yb is not None else p.y(0), x0, p.y(5), 0.09)
        x += r.uniform(0.3, 0.8)
        if r.random() < 0.85:
            z = r.random()
            if z < 0.3:
                p.glyph(x, p.y(5) - (0 if r.random() < 0.5 else 0.1 * U), 0xE06D, r.uniform(1.0, 1.25))
            elif z < 0.55:
                ff = font(FETA, 200)
                b = ff.getbbox(chr(0xE08F), anchor="ls")
                ff = font(FETA, 200 * r.uniform(3.4, 4.8) * U / (b[3] - b[1]))
                b = ff.getbbox(chr(0xE08F), anchor="ls")
                p.d.text((x * U - b[0], p.y(2.5) - (b[1] + b[3]) / 2), chr(0xE08F), font=ff, fill=0, anchor="ls")
                x += max(0, (b[2] - b[0]) / U - 1.7)
            else:
                ff = font(pick(r, PROP), r.uniform(1.2, 2.0) * U)
                gg = r.uniform(1.0, 1.6)
                for t, yy in zip("TAB", (2.5 - gg, 2.5, 2.5 + gg)):
                    p.text(x + 0.5, p.y(yy), t, ff)
            x += 2.2

    def time(x):
        t = pick(r, TIMES, [2, 4, 8, 1, 1, 0.7, 1, 0.7, 3, 0.7, 1, 1.5, 1, 0.7, 2, 1])
        if t in ("C", "C|"):
            p.glyph(x - 0.8, p.y(2.5), 0xE08A if t == "C" else 0xE08B, r.uniform(1, 1.3))
        else:
            a, b = t.split("/")
            z = r.random()
            if z < 0.3:
                ff = font(FETA, 200)
                b0 = ff.getbbox("8", anchor="ls")
                hh = r.uniform(1.2, 2.3)
                ff = font(FETA, 200 * hh * U / max(1, -b0[1]))
                gp = r.uniform(0, 0.12)
                for q, yy in ((a, 2.5 - gp / 2), (b, 2.5 + hh + gp / 2)):
                    p.d.text((x * U, p.y(yy)), q, font=ff, fill=0, anchor="ms")
            elif z < 0.65:
                ss = r.uniform(0.6, 1.3)
                g = lambda q: "".join(chr(0xE080 + int(c)) for c in q)
                ff = font(MUSIC, 4 * ss * U)
                for q, yy in ((a, 2.5 - ss), (b, 2.5 + ss)):
                    p.d.text((x * U, p.y(yy)), g(q), font=ff, fill=0, anchor="ms")
            else:
                hh = r.uniform(1.4, 2.4)
                fn = pick(r, PROP)
                b0 = font(fn, 60).getbbox("4", anchor="ls")
                ff = font(fn, 60 * hh * U / max(1, -b0[1]))
                for q, yy in ((a, 2.5 - hh * 0.55), (b, 2.5 + hh * 0.55)):
                    p.text(x, p.y(yy), q, ff)
        p.mark(p.cols["time"], x, TIMES.index(t) + 1)

    if r.random() < 0.35:
        x += 1.1
        time(x)
        x += r.uniform(1.8, 3)
    style = pick(r, ["none", "below", "above", "both"], [3, 4, 2.5, 3])
    stem0 = r.uniform(0.25, 1.0)
    sl = r.uniform(1.5, 2.9)
    thr = style != "none" and r.random() < 0.42
    half = pick(r, ["short", "double", "shortfar"])
    st = r.uniform(0.05, 0.11)
    bt = r.uniform(0.25, 0.55)
    bs = r.uniform(0.5, 0.8)
    fl = r.uniform(0.6, 1.0)
    k0 = r.uniform(0.9, 2.2)
    k1 = r.uniform(0.5, 1.6)
    rests = r.random() < 0.6
    tupn = r.random() < 0.85
    fi = font(pick(r, PROP), r.uniform(0.8, 1.1) * U)

    def stems(evs, up):
        """evs: (x, valeur, points, triolet, {corde:case})"""
        sg = -1 if up else 1
        e = p.y(0) if up else p.y(5)
        name = "up" if up else "down"
        L = sl * U
        tip = e + sg * (stem0 * U + L)
        i = 0
        while i < len(evs):
            j = i + 1
            if evs[i][1] >= 4:
                while j < len(evs) and evs[j][1] >= 4 and evs[j][5] == evs[i][5]:
                    j += 1
            g = evs[i:j]
            tilt = 0 if r.random() < 0.65 or len(g) < 2 else r.uniform(-1.2, 1.2) * U * min(1, (g[-1][0] - g[0][0]) / 3)
            tips = []
            for q, (xx, v, dd, tr, no, _) in enumerate(g):
                ty = tip + (tilt * q / (len(g) - 1) if len(g) > 1 else 0)
                tips.append(ty)
                y0 = e + sg * stem0 * U
                if thr:
                    ii = min(no) if up else max(no)
                    y0 = p.y(ii) + sg * 0.62 * U
                if v == 2 and half == "short":
                    (
                        p.line(xx, e + sg * (stem0 * U + L * r.uniform(0.4, 0.6)) if not thr else ty, xx, y0, st)
                        if not thr
                        else (p.line(xx - 0.1, y0, xx - 0.1, ty, st), p.line(xx + 0.12, y0, xx + 0.12, ty, st))
                    )
                elif v == 2 and half == "double":
                    p.line(xx - 0.12, y0, xx - 0.12, ty, st)
                    p.line(xx + 0.12, y0, xx + 0.12, ty, st)
                elif v == 2:
                    p.line(xx, ty, xx, ty - sg * L * 0.45, st)
                elif v >= 3:
                    p.line(xx, y0, xx, ty, st)
                if v >= 2:
                    p.mark(p.cols[name], xx, v)
                if dd:
                    q0 = 0.14 if r.random() < 0.7 else 0.18
                    dxx = xx + r.uniform(0.3, 0.55)
                    dyy = e + sg * (stem0 * U + (L * r.uniform(0.2, 0.9) if v < 4 else L * r.uniform(0.1, 0.35)))
                    p.d.ellipse([(dxx - q0) * U, dyy - q0 * U, (dxx + q0) * U, dyy + q0 * U], fill=0)
                    p.mark(p.cols[name + "dot"], xx, 1)
                if tr:
                    p.mark(p.cols[name + "tup"], xx, 1)
            if len(g) == 1:
                xx, v = g[0][:2]
                if v >= 4:
                    p.glyph(xx - st / 2, tips[0], {4: 0xE240, 5: 0xE242, 6: 0xE244}[v] + (0 if up else 1), fl)
            else:
                for lv in range(1, 4):
                    q = 0
                    while q < len(g):
                        if g[q][1] < 3 + lv:
                            q += 1
                            continue
                        z = q
                        while z + 1 < len(g) and g[z + 1][1] >= 3 + lv:
                            z += 1
                        off = -sg * (lv - 1) * bs * U
                        if z > q:
                            xa, xb, ya, yb = g[q][0], g[z][0], tips[q], tips[z]
                        else:
                            left = q > 0 and (q == len(g) - 1 or r.random() < 0.5)
                            xa, xb = (g[q][0] - 0.6, g[q][0]) if left else (g[q][0], g[q][0] + 0.6)
                            ya = yb = tips[q]
                        w2 = bt * U / 2
                        p.d.polygon(
                            [
                                ((xa - st / 2) * U, ya + off - w2),
                                ((xb + st / 2) * U, yb + off - w2),
                                ((xb + st / 2) * U, yb + off + w2),
                                ((xa - st / 2) * U, ya + off + w2),
                            ],
                            fill=0,
                        )
                        q = z + 1
            if g[0][3] and tupn:
                q = 0
                while q < len(g):
                    sub = g[q : q + 3] if g[q][1] == 4 or r.random() < 0.3 else g[q : q + 6]
                    xm = (sub[0][0] + sub[-1][0]) / 2
                    yy = tip + sg * (bt / 2 + r.uniform(0.6, 0.95)) * U
                    p.text(xm, yy, str(len(sub)), fi)
                    if r.random() < 0.35 and len(sub) > 1:
                        for a, b2 in ((sub[0][0], xm - 0.5), (xm + 0.5, sub[-1][0])):
                            p.line(a, yy, b2, yy, 0.06)
                    q += len(sub)
            i = j

    prev = {}
    last = None
    rep = pick(r, [0.1, 0.3, 0.6])
    tight = r.random() < 0.3
    while x < w + 2:
        # une mesure : une ou deux voix
        voices = []
        tot = pick(r, [2.0, 3.0, 4.0, 4.0, 4.0, 3.0, 1.5])
        for v in range(2 if style == "both" else 1):
            t = 0
            ev = []
            gi = 0
            while t < tot - 1e-6:
                g = beat(r)
                gi += 1
                if sum(map(ticks, g)) + t > tot + 1e-6:
                    g = [(4, 0, 0)]
                for q in g:
                    ev.append([t, q, gi + (0 if sum(map(ticks, g)) <= 1.01 else 0)])
                    t += ticks(q)
            voices.append(ev)
        on = sorted({round(e[0], 5) for v in voices for e in v})
        pos = {}
        gho = {}
        kind = pick(r, ["lin", "log", "log"])
        for a, t in enumerate(on):
            d = (on[a + 1] if a + 1 < len(on) else tot) - t
            gho[t] = 0 if r.random() < 0.9 else (1 if r.random() < 0.6 else 2)
            if gho[t]:
                x += 0.45 * wid + 0.1
            pos[t] = x
            if gho[t]:
                x += 0.45 * wid + 0.1
            x += max(
                (0.55 if tight else 0.75) + wid * (0.9 if tight else 1.0),
                k0 * (0.35 + k1 * d) if kind == "lin" else k0 * (0.55 + 0.33 * k1 * math.log2(1 + 4 * d)),
            ) * r.uniform(0.93, 1.07)
        placed = {}
        for vi, ev in enumerate(voices):
            row = []
            for t, v, g in ev:
                xx = pos[round(t, 5)]
                if rests and r.random() < 0.09 and style != "none" and v[0] < 6:
                    c = {1: 0xE4E3, 2: 0xE4E4, 3: 0xE4E5, 4: 0xE4E6, 5: 0xE4E7}[v[0]]
                    ss = r.uniform(0.65, 1.0)
                    yy = p.y(2.5 if style != "both" else (1 if vi == 0 else 4)) + r.uniform(-0.3, 0.3) * U
                    if round(t, 5) in placed:
                        continue
                    p.glyph(xx - 0.5 * ss, yy, c, ss)
                    p.mark(p.cols["rest"], xx, v[0])
                    if v[1]:
                        p.glyph(xx + 0.8 * ss, yy - 0.25 * ss * U, 0xE1E7, ss)
                        p.mark(p.cols["restdot"], xx, 1)
                    row.append(None)
                    continue
                no = frets(r)
                if last is not None and r.random() < rep:
                    no = (
                        dict(last)
                        if r.random() < 0.6
                        else {i: (q if q == 25 else int(np.clip(q + r.integers(-3, 4), 0, 24))) for i, q in last.items()}
                    )
                last = dict(no)
                if style == "both":
                    if vi == 0:
                        no = {i: q for i, q in no.items() if i < 4} or {int(r.integers(0, 4)): int(r.integers(0, 13))}
                    else:
                        no = {int(r.integers(3, 6)): int(r.integers(0, 8))}
                old = placed.setdefault(round(t, 5), {})
                no = {i: q for i, q in no.items() if i not in old} or no
                old.update(no)
                row.append((xx, v[0], v[1], v[2], no, g))
            run = []
            for e in row + [None]:
                if e is None:
                    if run and style != "none":
                        stems(run, style == "above" or (style == "both" and vi == 0))
                    run = []
                else:
                    run.append(e)
        for t, no in placed.items():
            xx = pos[t]
            gh = gho[t]
            circ = circled and r.random() < 0.4
            for i, q in no.items():
                s = "x" if q == 25 else str(q)
                if q == 25 and r.random() < 0.3:
                    s = "X"
                par = gh == 1 or (gh == 2 and r.random() < 0.5)
                s2 = "(" + s + ")" if par else s
                pad = (0.12 * U, 0.02 * U) if bgm == "box" else (0.02 * U, -0.1 * U)
                b = p.text(xx, p.y(i) + dy, s2, f, ink, bg=None if bgm == "none" else 255, pad=pad)
                if circ:
                    m = 0.15 * U
                    p.d.ellipse([b[0] - m, b[1] - m, b[2] + m, b[3] + m], outline=0, width=max(1, int(0.06 * U)))
                p.mark(p.fret[i], xx, q + 1)
                if par:
                    p.mark(p.par[i], xx, 1)
                if i in prev and 0 < xx - prev[i][0] < 4 and r.random() < 0.07:
                    z = r.random()
                    a, b2 = prev[i][0] + 0.4, xx - 0.4
                    if z < 0.4 and b2 > a:
                        p.arc(a, b2, p.y(i) - 0.5 * U, True, 0.08)
                    elif b2 > a + 0.2:
                        s3 = pick(r, [-1, 1])
                        p.line(a, p.y(i) + s3 * 0.3 * U, b2, p.y(i) - s3 * 0.3 * U, 0.07)
                prev[i] = (xx,)
            if r.random() < 0.03:  # flèche de battement ou arpège
                xa = xx - 0.75
                p.line(xa, p.y(min(no)), xa, p.y(max(no)), 0.07)
                yy = p.y(min(no))
                p.d.polygon([(xa * U, yy - 0.3 * U), ((xa - 0.2) * U, yy + 0.2 * U), ((xa + 0.2) * U, yy + 0.2 * U)], fill=0)
            if r.random() < 0.02:  # tiré
                i = min(no)
                xe = xx + 1.1
                ye = p.y(0) - 1.2 * U
                p.d.line([((xx + 0.4) * U + q * q / 100 * 0.7 * U, p.y(i) + (ye - p.y(i)) * q / 10) for q in range(11)], fill=0, width=3)
                p.text(xe, ye - 0.6 * U, pick(r, ["full", "1/2", "1", "1½"]), fit)
        x += r.uniform(0, 0.8)
        bar(x, pick(r, list(BARS), [14, 1.2, 1, 1, 1, 0.4]))
        x += r.uniform(0.9, 2.2)
        if r.random() < 0.06:
            x += 0.3
            time(x)
            x += 1.7
        if r.random() < 0.3:
            p.text(x - r.uniform(0.6, 1.4), p.y(0) - r.uniform(0.8, 1.4) * U, str(r.integers(1, 99)), fit)
    # textes autour
    for _ in range(r.integers(0, 5)):
        t = pick(
            r,
            [
                "Am",
                "C",
                "G7",
                "Dm7",
                "Em",
                "F#m",
                "P.M. - - - - -|",
                "let ring - - - -",
                "H",
                "P",
                "sl.",
                "H P",
                "Intro",
                "A.H.",
                "Verse 1",
                "T",
                "3",
                "3",
                "6",
                "1",
                "2",
                "4",
                "0",
                "①",
                "②",
                "③",
                "⑤",
                "(3)",
                "i m a",
                "p i m a",
                "~~~~~~",
                "rit.",
                "mf",
                "D.S. al Coda",
                "BU",
                "1/4",
                "w/bar",
                "Capo 3",
                "love me ten-der",
                "oh  when the",
                "Ré",
                "Sol",
                "Si♭",
            ],
        )
        up = r.random() < 0.65
        yy = (p.y(0) - r.uniform(1.0, 3.8) * U) if up else p.y(5) + r.uniform(1.1, 4) * U
        if style in ("above", "both") and up or style in ("below", "both") and not up:
            yy = (p.y(0) - 3.9 * U) if up else p.y(5) + 4 * U
        p.text(r.uniform(0, w), yy, t, font(pick(r, PROP), r.uniform(0.7, 1.3) * U))
    neighbours(r, p)
    return p


NEAR = []


def neighbours(r, p):
    """les hampes et les textes des systèmes d'au-dessus et d'en dessous dépassent dans la bande"""
    im = np.array(p.im)
    full = (TOP + 100) * K
    for below in (True, False):
        if not NEAR or r.random() < 0.5:
            continue
        o = NEAR[r.integers(len(NEAR))]
        gap = int(r.uniform(5.0, 9.0) * U)
        # o, décalée d'un système : sa première corde est à gap sous notre dernière
        dy = (full + gap - TOP * K) if below else (TOP * K - gap - full)
        lim = int((full + r.uniform(0.35, 0.6) * gap) if below else (TOP * K - r.uniform(0.35, 0.6) * gap))
        a = np.full_like(im, 255)
        if below:
            a[max(dy, 0) :] = o[: a.shape[0] - dy]
            a[:lim] = 255
        else:
            a[:dy] = o[-dy:]
            a[max(0, lim) :] = 255
        im = np.minimum(im, a[:, ::-1] if r.random() < 0.5 else a)
    if len(NEAR) < 40:
        NEAR.append(np.array(p.im))
    elif r.random() < 0.2:
        NEAR[r.integers(40)] = np.array(p.im)
    p.im = Image.fromarray(im)


def ascii_(r, w):
    p = Page(r, w)
    fp = pick(r, MONO)
    cw = r.uniform(0.42, 0.62)
    f = font(fp, cw * U / font(fp, 1000).getlength("0") * 1000)
    x = r.uniform(-6, 1.5)
    lab = r.random() < 0.8
    bb = f.getbbox("-", anchor="ls")
    off = -(bb[1] + bb[3]) / 2
    off = off if abs(off) < U else 0.3 * U  # la ligne des tirets est sur la corde

    def put(i, c, xx):
        p.d.text((xx * U, p.y(i) + off), c, font=f, fill=ink, anchor="ls")

    ink = pick(r, [0, 0, 40, 90])
    dash = pick(r, ["-", "-", "-", "-", "–", "_"], [8, 8, 8, 8, 1, 0])
    if lab and x > -1:
        for i, c in enumerate(pick(r, ["eBGDAE", "EBGDAE", "ebgdae"])):
            put(i, c, x)
        x += cw

    def column(chars, xx):
        for i in range(6):
            put(i, chars[i], xx)

    def barl(xx):
        column("|" * 6, xx)
        p.mark(p.cols["bar"], xx + cw / 2, 1)

    barl(x)
    x += cw
    run = 0
    gap = pick(r, [1, 2, 3])
    last = None
    rep = pick(r, [0.1, 0.3, 0.6])
    while x < w:
        for _ in range(int(r.integers(1, 2 + gap * 2))):
            column(dash * 6, x)
            x += cw
        if r.random() < 0.09:
            if r.random() < 0.1:
                column([dash, dash, "*", "*", dash, dash], x)
                x += cw
            barl(x)
            x += cw
            if r.random() < 0.06:
                barl(x)
                x += cw
            last = None if r.random() < 0.5 else last
            continue
        no = dict(last) if last is not None and r.random() < rep else frets(r)
        last = no
        par = r.random() < 0.03
        wd = max(len(str(q)) if q < 25 else 1 for q in no.values())
        xs = x
        if par:
            column(["(" if i in no else dash for i in range(6)], x)
            x += cw
        for i in range(6):
            s = ("x" if no[i] == 25 else str(no[i])) if i in no else ""
            left = r.random() < 0.15 and len(s) < wd
            s = s.rjust(wd, dash) if left else s.ljust(wd, dash)
            for q, c in enumerate(s):
                put(i, c, x + q * cw)
            if i in no:
                n = 1 if no[i] == 25 else len(str(no[i]))
                a = x + (wd - n if left else 0) * cw
                p.mark(p.fret[i], a + n * cw / 2, no[i] + 1)
                if par:
                    p.mark(p.par[i], a + n * cw / 2, 1)
        x += wd * cw
        if par:
            column([")" if i in no else dash for i in range(6)], x)
            x += cw
        if r.random() < 0.1:
            c = pick(r, ["h", "p", "/", "\\", "b", "r", "~", "s", "t", "^", "v"])
            i = list(no)[0]
            column([c if j == i else dash for j in range(6)], x)
            x += cw
    for _ in range(r.integers(0, 3)):
        up = r.random() < 0.6
        p.d.text(
            (r.uniform(0, w) * U, p.y(0) - 1.0 * U + off if up else p.y(5) + 1.0 * U + off),
            pick(r, ["PM-----|", "Am   F   C", "1 & 2 & 3 & 4 &", "let ring", "G        D/F#", "h p h", "x2"]),
            font=f,
            fill=ink,
            anchor="ls",
        )
    return p


def degrade(r, im):
    """im : uint8 à l'échelle 2 ; renvoie l'image finale à 20 px par interligne, un peu mal redressée"""
    h, w = im.shape
    W = w // K
    # redressement imparfait
    if r.random() < 0.8:
        a = np.arange(W, dtype=np.float32)
        yy = np.arange(H, dtype=np.float32)
        wob = r.uniform(-1.6, 1.6) + r.uniform(0, 1.3) * np.sin(a / r.uniform(60, 400) + r.uniform(0, 6))
        sc = 1 + r.uniform(-0.018, 0.018)
        sl = r.uniform(-0.02, 0.02)
        my = ((yy[:, None] - 138) * sc + 138 + wob[None]) * K
        mx = (a[None] + sl * (yy[:, None] - 138)) * K
        im = cv2.GaussianBlur(im, (0, 0), 0.7)
        out = cv2.remap(im, np.broadcast_to(mx, (H, W)).astype(np.float32), my.astype(np.float32), cv2.INTER_LINEAR, borderValue=255)
    else:
        out = cv2.resize(im, (W, H), interpolation=cv2.INTER_AREA)
    if r.random() < 0.65:  # résolution d'origine plus faible
        k = r.uniform(0.42, 1.0)
        t = cv2.resize(out, None, fx=k, fy=k, interpolation=cv2.INTER_AREA)
        out = cv2.resize(t, (W, H), interpolation=cv2.INTER_CUBIC if r.random() < 0.5 else cv2.INTER_LINEAR)
    if r.random() < 0.35:
        out = cv2.GaussianBlur(out, (0, 0), r.uniform(0.4, 1.4))
    f = out.astype(np.float32)
    if r.random() < 0.25:  # encre qui bave ou qui manque
        k = np.ones((2, 2), np.uint8)
        f = (cv2.erode if r.random() < 0.6 else cv2.dilate)(f, k) * 0.6 + f * 0.4
    lo = r.uniform(0, 110) if r.random() < 0.6 else 0
    hi = r.uniform(max(150, lo + 70), 255) if r.random() < 0.6 else 255
    f = lo + f * (hi - lo) / 255
    if r.random() < 0.35:  # ombre
        g = cv2.resize(r.uniform(0.6, 1.1, (3, 6)).astype(np.float32), (W, H), interpolation=cv2.INTER_CUBIC)
        f *= g
    if r.random() < 0.6:
        f += r.normal(0, r.uniform(1, 12), f.shape)
    f = np.clip(f, 0, 255).astype(np.uint8)
    if r.random() < 0.4:
        f = cv2.imdecode(cv2.imencode(".jpg", f, [1, int(r.integers(25, 90))])[1], 0)
    if r.random() < 0.12:
        f = cv2.threshold(f, 0, 255, cv2.THRESH_BINARY + cv2.THRESH_OTSU)[1]
    return f


def sample(seed, w=64):
    r = np.random.default_rng(seed)
    p = (ascii_ if r.random() < 0.25 else engraved)(r, w)
    return p, r


def write(out, count, seed, part, parts):
    """Une part des exemples : images dans x{part}.npy, réponses dans y{part}.npz."""
    cv2.setNumThreads(1)
    images = np.lib.format.open_memmap(f"{out}/x{part}.npy", "w+", np.uint8, (count, H, WIDTH))
    frets, brackets = np.zeros((2, count, 6, WIDTH // COL), np.uint8)
    columns = np.zeros((count, len(KEYS), WIDTH // COL), np.uint8)
    for i in range(count):
        p, r = sample(seed + part + parts * i)
        images[i] = degrade(r, np.array(p.im))
        frets[i], brackets[i] = p.fret, p.par
        for k, key in enumerate(KEYS):
            columns[i, k] = p.cols[key]
    np.savez_compressed(f"{out}/y{part}.npz", F=frets, P=brackets, Q=columns)


def look(seed):
    """Six exemples, avec les cases soulignées en rouge et les autres réponses en haut."""
    for i in range(30):
        sample(10**6 + i)
    rows = []
    for i in range(seed, seed + 6):
        p, r = sample(i)
        v = cv2.cvtColor(degrade(r, np.array(p.im)), cv2.COLOR_GRAY2BGR)
        for string in range(6):
            for c in np.flatnonzero(p.fret[string]):
                v[TOP + 20 * string - 1 : TOP + 20 * string + 1, c * COL : c * COL + COL] = (0, 0, 255)
        colours = {"bar": (255, 0, 0), "time": (0, 160, 0), "up": (0, 0, 255), "down": (255, 0, 255), "rest": (0, 128, 255)}
        for k, (key, colour) in enumerate(colours.items()):
            for c in np.flatnonzero(p.cols[key]):
                v[4 * k : 4 * k + 4, c * COL : c * COL + COL] = colour
        rows.append(v)
    cv2.imwrite("look.png", np.vstack(rows))


if __name__ == "__main__":
    if sys.argv[1] == "--look":
        look(int(sys.argv[2]))
    else:
        out, total, seed, parts = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]) if len(sys.argv) > 3 else 0, 4
        os.makedirs(out, exist_ok=True)
        workers = [multiprocessing.Process(target=write, args=(out, total // parts, seed, k, parts)) for k in range(parts)]
        [w.start() for w in workers]
        [w.join() for w in workers]
