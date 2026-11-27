"""PC reference for the Android SA3 engine (:soundgen Sa3Engine): the SAME pipeline the Java code implements
(official optimized/tflite rung models via LiteRT CompiledModel), with the SAME deterministic
SplitMix64+Box-Muller noise, so phone and PC can be compared stage by stage.

usage: python -I sa3_port_ref.py MODELS_DIR parity
       python -I sa3_port_ref.py MODELS_DIR gen "prompt" SECONDS SEED OUT.wav [THREADS]
"""
import sys, math, time, wave
import numpy as np
import sentencepiece as spm
from ai_edge_litert.compiled_model import CompiledModel, Options
from ai_edge_litert.cpu_options import CpuOptions

SR, SPL, TOK, DIM, MEM, CH = 44100, 4096, 256, 768, 64, 256
DIT_RUNGS = [8, 48, 96, 192, 416, 704, 1056, 1292]
DEC_RUNGS = [2, 4, 8, 12, 16, 32, 64, 128, 256]
DEC_TRIM, STITCH_TRIM = 16, 8
M64 = (1 << 64) - 1


class Noise:
    def __init__(self, seed): self.s = seed & M64
    def _next(self):
        self.s = (self.s + 0x9E3779B97F4A7C15) & M64
        z = self.s
        z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & M64
        z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & M64
        return z ^ (z >> 31)
    def gauss(self, n):
        out = np.empty(n, np.float32)
        for i in range(n):
            u1 = ((self._next() >> 11) + 1) * (1.0 / 9007199254740992.0)
            u2 = (self._next() >> 11) * (1.0 / 9007199254740992.0)
            out[i] = math.sqrt(-2.0 * math.log(u1)) * math.cos(2.0 * math.pi * u2)
        return out


def schedule(steps):
    t = np.linspace(1.0, 0.0, steps + 1).astype(np.float32)
    logsnr = np.float32(2.0) - t * np.float32(2.0 - (-6.2))
    s = (1.0 / (1.0 + np.exp(logsnr))).astype(np.float32)
    s[t <= 0] = 0.0; s[t >= 1] = 1.0; s[0] = 1.0
    return s


def model(path, threads):
    return CompiledModel.from_file(path, options=Options(cpu_options=CpuOptions(
        num_threads=threads, xnnpack_weight_cache_path=path + ".pc.xnnwc")))


def sig_index(m, key):
    for i in range(m.get_num_signatures()):
        if m.get_signature_by_index(i)["key"] == key: return i
    raise KeyError(key)


def stats(name, a):
    a = np.asarray(a, np.float64).ravel()
    print(f"  {name}: n={a.size} sum={a.sum():.6f} abs={np.abs(a).sum():.6f} "
          f"first={[round(float(x), 6) for x in a[:6]]}", flush=True)


class Ctx:
    def __init__(self, d, threads):
        self.d, self.threads = d, threads
        self.sp = spm.SentencePieceProcessor(); self.sp.LoadFromFile(d + "/tokenizer.model")

    def t5(self, prompt):
        ids = np.zeros((1, TOK), np.int32); mask = np.zeros((1, TOK), np.int32)
        toks = self.sp.Encode(prompt)[:TOK]; ids[0, :len(toks)] = toks; mask[0, :len(toks)] = 1
        m = model(self.d + "/t5gemma/encoder_fp16.tflite", self.threads)
        inb, outb = m.create_input_buffers(0), m.create_output_buffers(0)
        inb[0].write(ids); inb[1].write(mask)          # T5 raw order == args_0 ids, args_1 mask
        m.run_by_index(0, inb, outb)
        h = np.asarray(outb[0].read(TOK * DIM, np.float32)).reshape(1, TOK, DIM).copy()
        return toks, h, mask.astype(np.float32)


class DiT:
    """RungDiT mirror; positional buffers follow the RAW input order dumped from the file."""
    RAW = ["lac", "t5h", "t5m", "x", "am", "sec", "gc"]   # raw order of serving_default_args_5,2,3,0,6,4,1
    def __init__(self, path, threads, L, t5h, t5m, seconds):
        self.m = model(path, threads); self.L = L
        self.R = next(r for r in DIT_RUNGS if r >= L); self.si = sig_index(self.m, f"s{self.R}")
        self.gi = sig_index(self.m, "gcond")
        self.inb, self.outb = self.m.create_input_buffers(self.si), self.m.create_output_buffers(self.si)
        self.ginb, self.goutb = self.m.create_input_buffers(self.gi), self.m.create_output_buffers(self.gi)
        self.seconds = float(seconds)
        am = np.zeros((1, 1, 1, MEM + self.R), np.float32); am[..., MEM + L:] = -1e9
        self.w("am", am); self.w("lac", np.zeros((1, 257, self.R), np.float32))
        self.w("sec", np.array([seconds], np.float32)); self.w("t5h", t5h); self.w("t5m", t5m)
    def w(self, k, a): self.inb[self.RAW.index(k)].write(np.ascontiguousarray(a, np.float32))
    def gc(self, t):
        self.ginb[0].write(np.array([self.seconds], np.float32)); self.ginb[1].write(np.array([t], np.float32))
        self.m.run_by_index(self.gi, self.ginb, self.goutb)
        return np.asarray(self.goutb[0].read(6144, np.float32)).reshape(1, 6144).copy()
    def __call__(self, x, t):
        xp = np.zeros((1, CH, self.R), np.float32); xp[:, :, :self.L] = x
        self.w("x", xp); self.w("gc", self.gc(t))
        self.m.run_by_index(self.si, self.inb, self.outb)
        v = np.asarray(self.outb[0].read(CH * self.R, np.float32)).reshape(1, CH, self.R)
        return v[:, :, :self.L].copy()


class Dec:
    def __init__(self, path, threads):
        self.m = model(path, threads); self.bufs = {}
    def run(self, lat, size):
        L = lat.shape[2]
        if L < size: lat = np.concatenate([lat, np.repeat(lat[:, :, -1:], size - L, 2)], 2)
        si = sig_index(self.m, f"s{size}")
        if si not in self.bufs: self.bufs[si] = (self.m.create_input_buffers(si), self.m.create_output_buffers(si))
        inb, outb = self.bufs[si]
        inb[0].write(np.ascontiguousarray(lat[:, :, :size], np.float32)); self.m.run_by_index(si, inb, outb)
        y = np.asarray(outb[0].read(2 * size * SPL, np.float32)).reshape(1, 2, size * SPL)
        return y[:, :, :L * SPL]
    def best(self, L):
        c = []
        for R in DEC_RUNGS:
            if R == L: c.append(((R, 1), R))
            elif R < L and R - 2 * DEC_TRIM > 0:
                n = self.nwin(L, R); c.append(((n * R, n), R))
        return min(c)[1] if c else next((R for R in DEC_RUNGS if R >= L), DEC_RUNGS[-1])
    def nwin(self, L, C):
        if L <= C: return 1
        st = list(range(0, L - C, C - 2 * DEC_TRIM))
        if not st or st[-1] != L - C: st.append(L - C)
        return len(st)
    def decode(self, lat):
        L = lat.shape[2]; C = self.best(L)
        if L <= C: return self.run(lat, C)
        st = list(range(0, L - C, C - 2 * DEC_TRIM))
        if not st or st[-1] != L - C: st.append(L - C)
        out = np.zeros((1, 2, L * SPL), np.float32)
        for k, s in enumerate(st):
            y = self.run(lat[:, :, s:s + C], C)
            lo = 0 if k == 0 else STITCH_TRIM; hi = C if s + C >= L else C - STITCH_TRIM
            out[:, :, (s + lo) * SPL:(s + hi) * SPL] = y[:, :, lo * SPL:hi * SPL]
        return out


def parity(d, threads):
    """Deterministic single forwards; the phone's PARITY mode prints the same lines."""
    c = Ctx(d, threads)
    toks, h, m = c.t5("Heavy rain on a tin roof, distant thunder")
    print("  tokens:", toks); stats("t5_hidden", h)
    L = 96
    dit = DiT(d + "/sa3-sm-sfx/dit_w8a8.tflite", threads, L, h, m, 10.0)
    stats("gcond(10,0.5)", dit.gc(0.5))
    x = np.sin(0.01 * np.arange(CH * L, dtype=np.float64)).astype(np.float32).reshape(1, CH, L)
    stats("dit_v(s96,t=0.5)", dit(x, 0.5))
    lat = (0.5 * np.cos(0.003 * np.arange(CH * 64, dtype=np.float64))).astype(np.float32).reshape(1, CH, 64)
    stats("dec(s64)", Dec(d + "/same-s/dec_w8a8.tflite", threads).run(lat, 64))
    stats("noise(seed=42,first 8)", Noise(42).gauss(8))


def gen(d, prompt, seconds, seed, out, threads, steps=8):
    c = Ctx(d, threads); T = time.perf_counter()
    L = max(1, math.ceil(seconds * SR / SPL))
    t0 = time.perf_counter(); toks, h, m = c.t5(prompt); print(f"  t5 {1000*(time.perf_counter()-t0):.0f} ms  tokens={toks}")
    n = Noise(seed); x = n.gauss(CH * L).reshape(1, CH, L)
    t0 = time.perf_counter(); dit = DiT(d + "/sa3-sm-sfx/dit_w8a8.tflite", threads, L, h, m, seconds)
    print(f"  dit load {1000*(time.perf_counter()-t0):.0f} ms  L={L} rung={dit.R}")
    sig = schedule(steps); t0 = time.perf_counter()
    for i in range(steps):
        tc, tn = float(sig[i]), float(sig[i + 1])
        den = x - np.float32(tc) * dit(x, tc)
        x = ((1 - np.float32(tn)) * den + np.float32(tn) * n.gauss(CH * L).reshape(1, CH, L)) if (i < steps - 1 and tn > 0) else den
        x = x.astype(np.float32)
    print(f"  sample {1000*(time.perf_counter()-t0):.0f} ms ({steps} steps)"); stats("latents", x); del dit
    t0 = time.perf_counter(); dl = x if L % 2 == 0 else np.concatenate([x, x[:, :, -1:]], 2)
    a = Dec(d + "/same-s/dec_w8a8.tflite", threads).decode(dl)[0, :, :L * SPL][:, :int(round(seconds * SR))]
    print(f"  decode {1000*(time.perf_counter()-t0):.0f} ms"); stats("audio", a)
    pcm = np.rint(np.clip(a, -1, 1) * 32767).astype(np.int16).T
    with wave.open(out, "wb") as w: w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm.tobytes())
    tot = time.perf_counter() - T; print(f"  total {tot:.2f}s -> {seconds/tot:.2f}x realtime -> {out}")


if __name__ == "__main__":
    d, mode = sys.argv[1], sys.argv[2]
    if mode == "parity": parity(d, int(sys.argv[3]) if len(sys.argv) > 3 else 8)
    else: gen(d, sys.argv[3], float(sys.argv[4]), int(sys.argv[5]), sys.argv[6], int(sys.argv[7]) if len(sys.argv) > 7 else 8)
