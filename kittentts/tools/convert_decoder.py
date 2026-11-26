"""Export the KittenTTS 2 TorchScript decoder (cpp/<variant>/decoder.pt) to ONNX.

Usage:  python -I convert_decoder.py <decoder.pt> <voice.json> <out.onnx> [--deterministic]

<voice.json> is any ONE split voice file (voices/<Name>.json); it only supplies example
inputs for tracing. The graph keeps dynamic T (tokens), P (prompt tokens) and F (prompt
frames). STFT/ISTFT (n_fft 16, hop 4, periodic hann) are rewritten as real Conv /
ConvTranspose with DFT bases, and the "complex" spectrum travels as a real [..., 2] tensor,
so the result runs on a stock ONNX Runtime CPU build (opset 17).

--deterministic replaces the decoder's 3 random ops with zeros before export (debugging
only; check_parity.py neutralises them itself, so ship the default export).

Follow with onnx_postprocess.py (constants -> initializers, optional int8).
"""
import argparse
import json
import math
import time

import torch
from torch.onnx import register_custom_op_symbolic

ap = argparse.ArgumentParser()
ap.add_argument("decoder")
ap.add_argument("voice")
ap.add_argument("out")
ap.add_argument("--deterministic", action="store_true")
args = ap.parse_args()

N, HOP, F = 16, 4, 9
win = torch.hann_window(N, periodic=True).double()
n = torch.arange(N).double()
k = torch.arange(F).double()
ang = 2 * math.pi * k[:, None] * n[None, :] / N
W_STFT = torch.cat([torch.cos(ang) * win, -torch.sin(ang) * win], 0).unsqueeze(1).float()  # [18,1,16]
c = torch.full((F,), 2.0)
c[0] = 1
c[-1] = 1
re = (c[:, None] * torch.cos(ang)) / N
im = (-c[:, None] * torch.sin(ang)) / N
im[0] = 0
im[-1] = 0
W_ISTFT = (torch.cat([re, im], 0) * win).unsqueeze(1).float()  # [18,1,16]
W_ENV = (win * win).float().view(1, 1, N)


def const(g, t):
    return g.op("Constant", value_t=t)


def stft(g, x, *_):  # x [B,L] -> [B,9,T,2]
    y = g.op("Conv", g.op("Unsqueeze", x, const(g, torch.tensor([1]))), const(g, W_STFT),
             kernel_shape_i=[N], strides_i=[HOP])
    r, i = g.op("Split", y, const(g, torch.tensor([F, F])), axis_i=1, outputs=2)
    return g.op("Concat", g.op("Unsqueeze", r, const(g, torch.tensor([-1]))),
                g.op("Unsqueeze", i, const(g, torch.tensor([-1]))), axis_i=-1)


def view_as_real(g, x):
    return x


def complex_(g, r, i):
    return g.op("Concat", g.op("Unsqueeze", r, const(g, torch.tensor([-1]))),
                g.op("Unsqueeze", i, const(g, torch.tensor([-1]))), axis_i=-1)


def istft(g, x, *_):  # x [B,9,T,2] -> [B, HOP*(T-1)]  (center=True)
    r = g.op("Gather", x, const(g, torch.tensor(0)), axis_i=3)
    i = g.op("Gather", x, const(g, torch.tensor(1)), axis_i=3)
    y = g.op("ConvTranspose", g.op("Concat", r, i, axis_i=1), const(g, W_ISTFT),
             kernel_shape_i=[N], strides_i=[HOP])  # [B,1,N+HOP*(T-1)]
    ones = g.op("Slice", r, const(g, torch.tensor([0])), const(g, torch.tensor([1])), const(g, torch.tensor([1])))
    ones = g.op("Add", g.op("Mul", ones, const(g, torch.tensor(0.0))), const(g, torch.tensor(1.0)))  # [B,1,T]
    env = g.op("ConvTranspose", ones, const(g, W_ENV), kernel_shape_i=[N], strides_i=[HOP])
    y = g.op("Div", y, env)
    y = g.op("Squeeze", y, const(g, torch.tensor([1])))
    return g.op("Slice", y, const(g, torch.tensor([N // 2])), const(g, torch.tensor([-N // 2])),
                const(g, torch.tensor([1])))


for name, fn in [("aten::stft", stft), ("aten::view_as_real", view_as_real),
                 ("aten::complex", complex_), ("aten::istft", istft)]:
    register_custom_op_symbolic(name, fn, 17)


def zero_random_ops(module):
    """Rewrites aten::randn_like / aten::rand to zeros (same rewrite as check_parity.py)."""
    gr = module.graph
    torch._C._jit_pass_custom_pattern_based_rewrite_graph(
        "graph(%a, %b, %c, %d, %e, %f):\n  %r = aten::randn_like(%a, %b, %c, %d, %e, %f)\n  return (%r)",
        "graph(%a, %b, %c, %d, %e, %f):\n  %r = aten::zeros_like(%a, %b, %c, %d, %e, %f)\n  return (%r)", gr)
    torch._C._jit_pass_custom_pattern_based_rewrite_graph(
        "graph(%a, %b, %c, %d, %e):\n  %r = aten::rand(%a, %b, %c, %d, %e)\n  return (%r)",
        "graph(%a, %b, %c, %d, %e):\n  %r = aten::zeros(%a, %b, %c, %d, %e)\n  return (%r)", gr)
    left = [x.kind() for x in gr.nodes() if x.kind() in ("aten::rand", "aten::randn_like")]
    print("random ops left:", left)


m = torch.jit.load(args.decoder, map_location="cpu")
m.eval()
if args.deterministic:
    zero_random_ops(m)

v = json.load(open(args.voice, encoding="utf-8"))
gen = torch.Generator().manual_seed(1)
tokens = torch.cat([torch.randint(0, 4299, (1, 100), generator=gen), torch.full((1, 3), 4299)], 1)
pt = torch.tensor(v["prompt_token"][0]).unsqueeze(0)
pf = torch.tensor(v["prompt_feat"][0]).unsqueeze(0).float()
emb = torch.tensor(v["embedding"][0]).unsqueeze(0).float()
t = time.time()
torch.onnx.export(m, (tokens, pt, pf, emb), args.out, dynamo=False, opset_version=17,
                  input_names=["tokens", "prompt_token", "prompt_feat", "embedding"], output_names=["audio"],
                  dynamic_axes={"tokens": {1: "T"}, "prompt_token": {1: "P"}, "prompt_feat": {1: "F"},
                                "audio": {1: "S"}})
print("EXPORT OK %.0fs -> %s" % (time.time() - t, args.out))
