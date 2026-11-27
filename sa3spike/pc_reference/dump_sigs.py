"""Prints signature keys + input names/shapes of .tflite files (metadata only, no tensor allocation).
usage: python -I dump_sigs.py a.tflite [b.tflite ...]"""
import sys
from ai_edge_litert.interpreter import Interpreter
for p in sys.argv[1:]:
    it = Interpreter(model_path=p)   # metadata only, no allocate
    print("==", p)
    print(" raw inputs:", [(d["name"], list(d["shape"]), d["dtype"].__name__) for d in it.get_input_details()][:12])
    sl = it.get_signature_list()
    for k, v in sl.items():
        r = it.get_signature_runner(k) if k in ("gcond", "serving_default") or len(sl) < 3 else None
        ins = v["inputs"]; outs = v["outputs"]
        line = f"  sig {k}: in={ins} out={outs}"
        if r is not None:
            line += f"\n     in_details={ {n:(list(d['shape']),d['dtype'].__name__) for n,d in r.get_input_details().items()} }"
            line += f"\n     out_details={ {n:(list(d['shape']),d['dtype'].__name__) for n,d in r.get_output_details().items()} }"
        print(line)
