"""Le réseau : une bande de tablature en entrée, une réponse par corde et par colonne en sortie."""

import cv2
import numpy as np
import torch
import torch.nn as nn

# Ce qui se lit sur une colonne entière, et le nombre de réponses possibles
KEYS = ("bar", "time", "up", "updot", "uptup", "down", "downdot", "downtup", "rest", "restdot")
SIZES = (7, 17, 7, 2, 2, 7, 2, 2, 7, 2)


def cb(i, o, k=3, s=1, d=1, g=1):
    k = (k, k) if isinstance(k, int) else k
    d = (d, d) if isinstance(d, int) else d
    return nn.Sequential(
        nn.Conv2d(i, o, k, s, ((k[0] - 1) // 2 * d[0], (k[1] - 1) // 2 * d[1]), d, g, bias=False), nn.BatchNorm2d(o), nn.ReLU(inplace=True)
    )


class Res(nn.Module):
    """Bloc résiduel."""

    def __init__(s, c, d=1):
        super().__init__()
        s.a = cb(c, c, 3, 1, d)
        s.b = nn.Sequential(nn.Conv2d(c, c, 3, 1, (d[0], d[1]) if isinstance(d, tuple) else d, d, bias=False), nn.BatchNorm2d(c))

    def forward(s, x):
        return torch.relu(x + s.b(s.a(x)))


class R1(nn.Module):
    """Bloc résiduel le long du temps, qui voit d'autant plus loin que d est grand."""

    def __init__(s, c, d):
        super().__init__()
        s.a = nn.Sequential(
            nn.Conv2d(c, c, (1, 3), 1, (0, d), (1, d), bias=False),
            nn.BatchNorm2d(c),
            nn.ReLU(inplace=True),
            nn.Conv2d(c, c, 1, bias=False),
            nn.BatchNorm2d(c),
        )

    def forward(s, x):
        return torch.relu(x + s.a(x))


class Net(nn.Module):
    """string lit les 28 réponses de chaque corde (rien, cases 0 à 24, étouffée, parenthèses), cols celles de la colonne."""

    def __init__(s, a=12, b=28, c=40, e=96):
        super().__init__()
        s.stem = nn.Sequential(cb(1, a, 3, 2), cb(a, b, 3, 2), Res(b), cb(b, c), Res(c, (1, 2)))
        s.string = nn.Sequential(
            nn.Conv2d(c, e, (5, 5), (5, 1), (0, 2), bias=False),
            nn.BatchNorm2d(e),
            nn.ReLU(inplace=True),
            nn.Dropout(0.1),
            cb(e, e, (1, 3)),
            nn.Conv2d(e, 28, 1),
        )
        s.down = nn.Sequential(
            cb(c, c, 3, (2, 1)), cb(c, 24, 3), nn.Conv2d(24, e, (35, 1), bias=False), nn.BatchNorm2d(e), nn.ReLU(inplace=True)
        )
        s.time = nn.Sequential(R1(e, 1), R1(e, 2), R1(e, 4), R1(e, 8))
        s.cols = nn.Conv2d(e, sum(SIZES), 1)

    def forward(s, x):
        f = s.stem(x)
        g = s.string(f[:, :, 20:50])
        c = s.cols(s.time(s.down(f)))
        return g, c[:, :, 0]


def normalize(im):
    """L'encre entre 0 et 1, sans les ombres du papier. TabReader.ink fait exactement le même calcul."""
    bg = cv2.blur(cv2.dilate(cv2.blur(im, (3, 3)), np.ones((25, 25), np.uint8)), (41, 41)).astype(np.float32)
    x = np.clip(1 - im.astype(np.float32) / np.maximum(bg, 1), 0, 1)
    k = max(0.12, float(np.percentile(x[88:189], 98.5)))
    return np.clip(x / k, 0, 1.2)
