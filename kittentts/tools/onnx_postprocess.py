"""Post-process a convert_decoder.py export into the file the app ships as decoder.onnx.

Usage:  python -I onnx_postprocess.py <in.onnx> <out.onnx> [--int8]

1. Moves every large (> 1 KiB) Constant node into a graph initializer. The TorchScript
   exporter emits the weights as Constant nodes, which ONNX Runtime can neither share nor
   quantize.
2. --int8: dynamic int8 quantization of the MatMul/Gemm weights (activations stay float,
   quantized on the fly) - roughly 313 MB -> 177 MB.

Prints the output's size, IR version and opsets. The exporter gives IR 8 / opset 17, which the
APK's ONNX Runtime (1.28.2, from sherpa-onnx) supports; don't raise either without checking
that library.
"""
import argparse
import os
import tempfile

import onnx

ap = argparse.ArgumentParser()
ap.add_argument("src")
ap.add_argument("out")
ap.add_argument("--int8", action="store_true")
args = ap.parse_args()

m = onnx.load(args.src)
keep, moved = [], 0
for nd in m.graph.node:
    if (nd.op_type == "Constant" and len(nd.attribute) == 1 and nd.attribute[0].name == "value"
            and nd.attribute[0].t.ByteSize() > 1024):
        t = nd.attribute[0].t
        t.name = nd.output[0]
        m.graph.initializer.append(t)
        moved += 1
    else:
        keep.append(nd)
del m.graph.node[:]
m.graph.node.extend(keep)
print("constants moved to initializers:", moved)

if args.int8:
    from onnxruntime.quantization import QuantType, quantize_dynamic

    fd, tmp = tempfile.mkstemp(suffix=".onnx", dir=os.path.dirname(os.path.abspath(args.out)))
    os.close(fd)
    try:
        onnx.save(m, tmp)
        quantize_dynamic(tmp, args.out, weight_type=QuantType.QInt8, op_types_to_quantize=["MatMul", "Gemm"])
    finally:
        os.remove(tmp)
    print("int8 dynamic quantization done")
else:
    onnx.save(m, args.out)

out = onnx.load(args.out, load_external_data=False)
print("%s: %d bytes, IR %d, opsets %s" % (args.out, os.path.getsize(args.out), out.ir_version,
                                          [(o.domain or "ai.onnx", o.version) for o in out.opset_import]))
