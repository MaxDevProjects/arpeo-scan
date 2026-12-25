"""Écrit le réseau entraîné là où l'application le lit.

python export.py reseau.pt ../../engine/src/main/resources/tablature.onnx
"""

import sys

import torch

from network import Net

net = Net()
net.load_state_dict(torch.load(sys.argv[1]))
net.eval()
torch.onnx.export(
    net,
    torch.rand(1, 1, 280, 640),
    sys.argv[2],
    input_names=["image"],
    output_names=["strings", "columns"],
    dynamic_axes={"image": {3: "w"}, "strings": {3: "c"}, "columns": {2: "c"}},
    opset_version=17,
    dynamo=False,
)
