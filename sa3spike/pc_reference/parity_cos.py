"""Cosine/SNR of the phone's PARITY dumps vs the PC int8 + fp32 models (needs dit_fp32/dec_fp32 too).
usage: python -I parity_cos.py MODELS_DIR <dir containing sa3_port_ref.py> <dir with the pulled parity_*.f32>"""
import sys, numpy as np
sys.path.insert(0, sys.argv[2])
import sa3_port_ref as R
d, out = sys.argv[1], sys.argv[3]
c = R.Ctx(d, 8); _, h, m = c.t5("Heavy rain on a tin roof, distant thunder")
L = 96
x = np.sin(0.01 * np.arange(R.CH * L, dtype=np.float64)).astype(np.float32).reshape(1, R.CH, L)
lat = (0.5 * np.cos(0.003 * np.arange(R.CH * 64, dtype=np.float64))).astype(np.float32).reshape(1, R.CH, 64)
v = {k: R.DiT(f"{d}/sa3-sm-sfx/dit_{k}.tflite", 8, L, h, m, 10.0)(x, 0.5).ravel() for k in ("w8a8", "fp32")}
y = {k: R.Dec(f"{d}/same-s/dec_{k}.tflite", 8).run(lat, 64).ravel() for k in ("w8a8", "fp32")}
v["phone"] = np.fromfile(out + "/parity_dit_v.f32", np.float32); y["phone"] = np.fromfile(out + "/parity_dec.f32", np.float32)
cos = lambda a, b: float(np.dot(a, b) / (np.linalg.norm(a) * np.linalg.norm(b)))
snr = lambda ref, a: float(10 * np.log10((ref**2).sum() / ((ref - a)**2).sum()))
for name, t in (("DiT velocity", v), ("decoder audio", y)):
    print(f"{name}:")
    for a, b in (("pc w8a8", "w8a8"), ("phone w8a8", "phone")):
        print(f"   {a:11s} vs pc fp32 : cos {cos(t['fp32'], t[b]):.5f}  SNR {snr(t['fp32'], t[b]):5.1f} dB")
    print(f"   phone w8a8  vs pc w8a8 : cos {cos(t['w8a8'], t['phone']):.5f}  SNR {snr(t['w8a8'], t['phone']):5.1f} dB")
