"""Entraîne le réseau sur les exemples de generate.py. Une heure sur quatre cœurs suffit.

python train.py exemples reseau.pt [--minutes 60] [--rate 0.0025] [--start ancien.pt]
"""

import argparse
import math
import os
import time
from concurrent.futures import ThreadPoolExecutor

import cv2
import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as FN

from network import KEYS, SIZES, Net, normalize

options = argparse.ArgumentParser()
options.add_argument("examples")
options.add_argument("output")
options.add_argument("--minutes", type=float, default=60)
options.add_argument("--rate", type=float, default=2.5e-3)
options.add_argument("--start")
options = options.parse_args()

torch.set_num_threads(4)
cv2.setNumThreads(1)
images, answers = [], []
for k in range(4):
    if os.path.exists(f"{options.examples}/y{k}.npz"):
        z = np.load(f"{options.examples}/y{k}.npz")
        images.append(np.load(f"{options.examples}/x{k}.npy", mmap_mode="r"))
        answers.append((z["F"], z["P"], z["Q"]))
everything = [(a, i) for a in range(len(images)) for i in range(len(images[a]))]
val = [(a, i) for a, i in everything if i % 60 == 59]
tr = [t for t in everything if t[1] % 60 != 59]
rng = np.random.default_rng(0)
# On apprend sur des morceaux de 128 colonnes
CW = 128


def crop(a, i, c0):
    columns = slice(c0, c0 + CW)
    return (normalize(np.array(images[a][i][:, c0 * 4 : (c0 + CW) * 4])), *(kind[i][:, columns] for kind in answers[a]))


def batch(l):
    t = [crop(*q) for q in l]
    return [torch.from_numpy(np.stack(v)) for v in zip(*t)]


def soft(lo, y, g=1.5):
    """Entropie croisée focale ; les colonnes au bord d'un symbole ne comptent pas."""
    pos = y > 0
    near = FN.max_pool1d(pos.float().flatten(0, -2).unsqueeze(1), 3, 1, 1).squeeze(1).view(y.shape) > 0
    ce = FN.cross_entropy(lo, y.long(), reduction="none")
    w = (1 - torch.exp(-ce)) ** g * (pos | ~near)
    return (ce * w).sum() / max(1, pos.sum().item())


def among(lo, y, w):
    """Entropie croisée sur les seules colonnes qui comptent."""
    return (FN.cross_entropy(lo, y.long(), reduction="none") * w).sum() / w.sum().clamp(min=1)


def concerned(key, q, notes):
    """Les colonnes où une réponse a un sens : les notes pour une hampe, les hampes pour leur point."""
    if key in ("up", "down"):
        return notes
    return q[:, KEYS.index({"up": "up", "do": "down", "re": "rest"}[key[:2]])] > 0


def loss(o, b):
    g, c = o
    f, p, q = b[1:]
    total = soft(g[:, :27], f)
    if (f > 0).any():
        total = total + 0.15 * FN.binary_cross_entropy_with_logits(g[:, 27], p.float(), reduction="none")[f > 0].mean()
    notes = (q[:, 2] > 0) | (q[:, 5] > 0) | ((f > 0).any(1))
    for k, (key, lo) in enumerate(zip(KEYS, c.split(SIZES, 1))):
        y = q[:, k]
        if key in ("bar", "time", "rest"):
            total = total + 0.7 * soft(lo, y)
        elif key in ("up", "down"):
            total = total + among(lo, y, notes.float() * (1 + (y > 0)))
        else:
            total = total + 0.4 * among(lo, y, concerned(key, q, notes).float())
    return total


def evaluate(net):
    """La part, en %, de chaque sorte de symbole lue juste, et de symboles inventés (+, 0)."""
    net.eval()
    scores = {}

    def add(key, right, total):
        u = scores.setdefault(key, [0, 0])
        u[0] += int(right)
        u[1] += int(total)

    with torch.no_grad():
        for j in range(0, len(val), 16):
            b = batch([(a, i, int((i * 7) % 190)) for a, i in val[j : j + 16]])
            g, c = net(b[0].float()[:, None])
            f, p, q = b[1:]
            read = g[:, :27].argmax(1)
            for y, z in zip(f.flatten(0, 1).numpy(), read.flatten(0, 1).numpy()):
                edges = np.flatnonzero(np.diff(np.r_[0, y > 0, 0]))
                for first, end in zip(edges[::2], edges[1::2]):
                    if first >= 2 and end <= CW - 2:
                        add("cases", z[(first + end) // 2] == y[(first + end) // 2], 1)
                around = cv2.dilate((y > 0).astype(np.uint8)[None], np.ones((1, 7), np.uint8))[0]
                add("cases+", len(np.flatnonzero(np.diff(np.r_[0, (z > 0) & (around == 0), 0]))) // 2, (y > 0).any())
            notes = (f > 0).any(1)
            for k, (key, lo) in enumerate(zip(KEYS, c.split(SIZES, 1))):
                y, seen = q[:, k], lo.argmax(1)
                m = (y > 0) if key in ("bar", "time", "rest") else (y > 0) & concerned(key, q, y > 0)
                add(key, (seen == y)[m].sum(), m.sum())
                if key in ("up", "down"):
                    add(key + "0", (seen == y)[notes & (y == 0)].sum(), (notes & (y == 0)).sum())
                elif key in ("bar", "time", "rest"):
                    add(key + "+", ((seen > 0) & (FN.max_pool1d((y > 0).float(), 7, 1, 3) == 0)).sum(), m.sum())
    net.train()
    return " ".join(f"{k}={100 * a / max(1, b):.1f}" for k, (a, b) in scores.items())


net = Net()
print(len(everything), "bandes,", sum(p.numel() for p in net.parameters()), "poids", flush=True)
if options.start:
    net.load_state_dict(torch.load(options.start))
opt = torch.optim.AdamW(net.parameters(), options.rate, weight_decay=2e-4)
start, it, average, next_check = time.time(), 0, 0, 300
pool = ThreadPoolExecutor(2)


def draw():
    return batch([(*tr[rng.integers(len(tr))], int(rng.integers(0, 320 - CW))) for _ in range(16)])


waiting = [pool.submit(draw) for _ in range(4)]
while (done := (time.time() - start) / (options.minutes * 60)) < 1:
    for group in opt.param_groups:
        group["lr"] = options.rate * min(1, (it + 1) / 200) * (0.5 + 0.5 * math.cos(math.pi * done))
    b = waiting.pop(0).result()
    waiting.append(pool.submit(draw))
    value = loss(net(b[0].float()[:, None]), b)
    opt.zero_grad()
    value.backward()
    nn.utils.clip_grad_norm_(net.parameters(), 5)
    opt.step()
    average = 0.98 * average + 0.02 * value.item()
    it += 1
    if it % 100 == 0:
        print(it, f"{time.time() - start:.0f} s, perte {average / (1 - 0.98**it):.3f}", flush=True)
    if time.time() - start > next_check:
        torch.save(net.state_dict(), options.output)
        print(evaluate(net), flush=True)
        next_check += 600
torch.save(net.state_dict(), options.output)
print(evaluate(net), flush=True)
