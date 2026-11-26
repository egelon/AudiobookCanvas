"""Parity check: a shipped decoder.onnx vs the original TorchScript decoder.pt.

Usage:  python -I check_parity.py <decoder.pt> <decoder.onnx> <voices_dir>

The decoder samples noise (3 random ops), so outputs are only comparable with that noise
switched off: the torch graph gets aten::randn_like/rand -> zeros, and the ONNX graph's
RandomNormalLike/RandomUniformLike nodes are replaced IN MEMORY by zeros of the same shape
(the file on disk - the bytes the app ships - is untouched).

Metric: mean absolute log-magnitude spectral distance (STFT 1024/256). The noise floor is
torch itself at 1 vs 8 threads. Pass criteria (fp32): ONNX-vs-torch <= baseline + 0.1;
int8 (detected from MatMulInteger nodes): <= 0.35. Exit status 1 on failure.
"""
import argparse
import json
import sys
import time

import numpy as np
import onnx
import onnxruntime as ort
import torch
from onnx import helper, numpy_helper

ap = argparse.ArgumentParser()
ap.add_argument("decoder")
ap.add_argument("onnx")
ap.add_argument("voices")
args = ap.parse_args()

CASES = [("Kiki", 100), ("Bruno", 250), ("Claire", 60)]
INPUTS = ["tokens", "prompt_token", "prompt_feat", "embedding"]


def zero_random_ops_torch(module):
    gr = module.graph
    torch._C._jit_pass_custom_pattern_based_rewrite_graph(
        "graph(%a, %b, %c, %d, %e, %f):\n  %r = aten::randn_like(%a, %b, %c, %d, %e, %f)\n  return (%r)",
        "graph(%a, %b, %c, %d, %e, %f):\n  %r = aten::zeros_like(%a, %b, %c, %d, %e, %f)\n  return (%r)", gr)
    torch._C._jit_pass_custom_pattern_based_rewrite_graph(
        "graph(%a, %b, %c, %d, %e):\n  %r = aten::rand(%a, %b, %c, %d, %e)\n  return (%r)",
        "graph(%a, %b, %c, %d, %e):\n  %r = aten::zeros(%a, %b, %c, %d, %e)\n  return (%r)", gr)
    left = [x.kind() for x in gr.nodes() if x.kind() in ("aten::rand", "aten::randn_like")]
    if left:
        sys.exit("torch random ops not neutralised: %s" % left)


def zero_random_ops_onnx(model):
    """RandomNormalLike/RandomUniformLike(x) -> ConstantOfShape(Shape(x), 0.0f)."""
    nodes, replaced = [], 0
    for nd in model.graph.node:
        if nd.op_type in ("RandomNormalLike", "RandomUniformLike"):
            shape = nd.output[0] + "__zshape"
            nodes.append(helper.make_node("Shape", [nd.input[0]], [shape]))
            nodes.append(helper.make_node("ConstantOfShape", [shape], [nd.output[0]],
                                          value=numpy_helper.from_array(np.zeros(1, np.float32))))
            replaced += 1
        else:
            nodes.append(nd)
    del model.graph.node[:]
    model.graph.node.extend(nodes)
    return replaced


def logspec(x):
    s = torch.stft(torch.from_numpy(x).flatten(), 1024, 256, window=torch.hann_window(1024), return_complex=True)
    return torch.log(s.abs() + 1e-5)


def dist(a, b):
    if a.shape != b.shape:
        return float("inf")
    return (logspec(a) - logspec(b)).abs().mean().item()


m = torch.jit.load(args.decoder, map_location="cpu")
m.eval()
zero_random_ops_torch(m)

model = onnx.load(args.onnx)
quantized = any(nd.op_type in ("MatMulInteger", "DynamicQuantizeLinear") for nd in model.graph.node)
print("ONNX random ops neutralised:", zero_random_ops_onnx(model), "| int8:", quantized)
so = ort.SessionOptions()
so.intra_op_num_threads = 8
sess = ort.InferenceSession(model.SerializeToString(), so, providers=["CPUExecutionProvider"])
del model

base, err = [], []
for vname, ntok in CASES:
    v = json.load(open(f"{args.voices}/{vname}.json", encoding="utf-8"))
    tokens = torch.cat([torch.randint(0, 4299, (1, ntok), generator=torch.Generator().manual_seed(3)),
                        torch.full((1, 3), 4299)], 1)
    inp = (tokens, torch.tensor(v["prompt_token"][0]).unsqueeze(0),
           torch.tensor(v["prompt_feat"][0]).unsqueeze(0).float(),
           torch.tensor(v["embedding"][0]).unsqueeze(0).float())
    ref = {}
    for th in (1, 8):
        torch.set_num_threads(th)
        with torch.inference_mode():
            ref[th] = m(*inp).numpy()
    t = time.time()
    out = sess.run(None, {k: a.numpy() for k, a in zip(INPUTS, inp)})[0]
    to = time.time() - t
    b, e = dist(ref[1], ref[8]), dist(ref[8], out)
    base.append(b)
    err.append(e)
    print(f"{vname:7s} tok={ntok:3d} audio={ref[8].shape[1] / 24000:5.2f}s  torch1-vs-torch8={b:.3f}  "
          f"torch8-vs-onnx={e:.3f}  onnx={to:.2f}s")

b, e = max(base), max(err)
limit = 0.35 if quantized else b + 0.1
ok = e <= limit
print(f"worst: baseline={b:.3f} onnx={e:.3f} limit={limit:.3f} ({'int8' if quantized else 'fp32'}) -> "
      f"{'PASS' if ok else 'FAIL'}")
sys.exit(0 if ok else 1)
