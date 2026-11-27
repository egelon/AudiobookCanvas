"""Proves sa3_port_ref (the mirror Sa3Engine is ported from) equals Stability's UNMODIFIED upstream classes
(RungDiT, RungDecoder, tflite_pipeline.sample/build_pingpong_schedule) on identical inputs, and that the
SAME-S tile stitch is lossless (fp32: one s256 pass vs forced s128 tiles). Needs dec_fp32 in MODELS_DIR.
usage: python -I upstream_check.py MODELS_DIR UPSTREAM_TFLITE_DIR   (a checkout of stable-audio-3/optimized/tflite)
2026-11-27 result: latents/audio/stitch max|d| = 0 (bit-exact)."""
import os, sys, numpy as np
d, U = sys.argv[1], sys.argv[2]
sys.path[:0] = [os.path.dirname(os.path.abspath(__file__)), U, U + "/scripts"]
import sa3_port_ref as R
from models.defs import tflite_pipeline as P
from rung_dit import RungDiT
from rung_decoder import RungDecoder
prompt, seconds, seed, steps = "Heavy rain on a tin roof, distant thunder", 17.8, 42, 8
L = R.latents = max(1, int(np.ceil(seconds * 44100 / 4096)))
c = R.Ctx(d, 8); _, h, m = c.t5(prompt)
# --- mirror (sa3_port_ref) ---
n = R.Noise(seed); x = n.gauss(R.CH * L).reshape(1, R.CH, L)
dit = R.DiT(d + "/sa3-sm-sfx/dit_w8a8.tflite", 8, L, h, m, seconds); sig = R.schedule(steps)
for i in range(steps):
    tc, tn = float(sig[i]), float(sig[i + 1]); den = x - np.float32(tc) * dit(x, tc)
    x = ((1 - np.float32(tn)) * den + np.float32(tn) * n.gauss(R.CH * L).reshape(1, R.CH, L)) if (i < steps - 1 and tn > 0) else den
    x = x.astype(np.float32)
mirror_lat = x; del dit
# --- upstream, unmodified classes, same noise sequence ---
n = R.Noise(seed); x0 = n.gauss(R.CH * L).reshape(1, R.CH, L)
step_noise = [n.gauss(R.CH * L).reshape(1, R.CH, L) for _ in range(steps)]
up = RungDiT(d + "/sa3-sm-sfx/dit_w8a8.tflite", L, h, m, seconds, threads=8, weight_cache_path=d + "/sa3-sm-sfx/dit_w8a8.tflite.pc.xnnwc")
up_sig = P.build_pingpong_schedule(steps, 1.0)
print("schedule max|d|", float(np.abs(up_sig - sig).max()))
up_lat = P.sample(up, x0, step_noise, up_sig, None, None)
print("latents  max|d| %.3g  rel %.3g" % (np.abs(up_lat - mirror_lat).max(), np.abs(up_lat - mirror_lat).max() / np.abs(up_lat).max()))
md = R.Dec(d + "/same-s/dec_w8a8.tflite", 8).decode(mirror_lat)
ud = RungDecoder(d + "/same-s/dec_w8a8.tflite", threads=8, trim=16, weight_cache_path=d + "/same-s/dec_w8a8.tflite.pc.xnnwc").decode(up_lat)
print("audio    max|d| %.3g" % np.abs(md - ud).max())
# --- stitch losslessness with fp32 decoder: whole s256 vs forced s128 tiling ---
lat = np.concatenate([mirror_lat, mirror_lat[:, :, :64]], 2)[:, :, :256]
whole = RungDecoder(d + "/same-s/dec_fp32.tflite", threads=8, trim=16).decode(lat)
tiled = RungDecoder(d + "/same-s/dec_fp32.tflite", threads=8, trim=16, max_rung=128).decode(lat)
dd = np.abs(whole - tiled)[0].max(0); seg = dd.reshape(256, 4096).max(1)
print("fp32 whole-vs-tiled max|d| %.3g ; worst latent %d ; peak audio %.3f" % (dd.max(), int(seg.argmax()), float(np.abs(whole).max())))
print("per-latent max|d| around seams:", {i: round(float(seg[i]), 5) for i in range(100, 140, 4)})
