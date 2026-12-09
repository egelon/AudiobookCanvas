"""Score pause snapping against speech-recognition ground truth (collect.py output); the app's PauseFinder.

python -I score.py <collect_out.json>...

Prints: today's placement (bytes interpolated inside the line), the app's setting (PauseFinder's constants:
40 dB under the 95th-percentile frame, pauses >= 0.25 s, ordered alignment within 3 s, skip cost 2, length
weight 2), the best of a grid, and a held-out check (tune on half the clips, score the other half).
Error of a placement: 0 inside the gap after the sentence's last word (50 ms slack), else the distance to it.
"""
import itertools, json, sys

FR = 0.01  # s per RMS frame


def pauses(db, thr_db, min_s):
    ref = sorted(db)[int(0.95 * (len(db) - 1))]
    silent = [x < ref - thr_db for x in db]
    out, i, n = [], 0, len(db)
    while i < n:
        if silent[i]:
            j = i
            while j < n and silent[j]:
                j += 1
            if i > 0 and j < n and (j - i) * FR >= min_s:   # inner pauses only (not lead / tail silence)
                out.append((i * FR, j * FR))
            i = j
        else:
            i += 1
    return out


def err(t, b):
    lo = b["gt_end_s"] - 0.05
    hi = b["gt_next_start_s"] if b["gt_next_start_s"] is not None else b["gt_end_s"] + 0.3
    hi = max(hi, b["gt_end_s"])
    return 0.0 if lo <= t <= hi else min(abs(t - lo), abs(t - hi))


def align(ts, ps, win, skip_cost, w_len):
    """ts: interpolated times (sorted); ps: pauses. Returns a placement per t (pause start+0.03 or t)."""
    n, m = len(ts), len(ps)
    INF=1e18
    # dp[i][j]: best cost placing first i ends using first j pauses
    dp=[[INF]*(m+1) for _ in range(n+1)]; bk=[[None]*(m+1) for _ in range(n+1)]
    for j in range(m+1): dp[0][j]=0
    for i in range(1,n+1):
        for j in range(0,m+1):
            # end i unmatched
            if dp[i-1][j]+skip_cost<dp[i][j]: dp[i][j]=dp[i-1][j]+skip_cost; bk[i][j]=("skip",j)
            # pause j unused
            if j>0 and dp[i][j-1]<dp[i][j]: dp[i][j]=dp[i][j-1]; bk[i][j]=("unused",j-1)
            # end i -> pause j
            if j>0:
                p=ps[j-1]; t=ts[i-1]
                d=0 if p[0]<=t<=p[1] else min(abs(p[0]-t),abs(p[1]-t))
                if d<=win:
                    c=dp[i-1][j-1]+d-w_len*(p[1]-p[0])
                    if c<dp[i][j]: dp[i][j]=c; bk[i][j]=("match",j-1)
    out=[None]*n; i,j=n,m
    while i>0:
        k,jj=bk[i][j]
        if k=="skip": out[i-1]=ts[i-1]; i-=1
        elif k=="unused": j=jj
        else: out[i-1]=ps[jj][0]+0.03; i-=1; j=jj
    return out


APP = (40, 0.25, 3.0, 2.0, 2.0)
GRID = list(itertools.product((30, 35, 40, 45, 50), (0.15, 0.25, 0.35, 0.45), (2.0, 3.0, 4.0),
                              (1.0, 2.0, 3.0), (1.0, 2.0, 3.0)))


def errs(clips, cfg):
    thr, mn, win, sk, wl = cfg
    out = []
    for r in clips:
        bs = sorted(r["bounds"], key=lambda b: b["frac_bytes"])
        ts = [b["frac_bytes"] * r["dur_s"] for b in bs]
        out += [err(t, b) for b, t in zip(bs, align(ts, pauses(r["rms_db"], thr, mn), win, sk, wl))]
    return out


def today(clips):
    return [err(b["frac_bytes"] * r["dur_s"], b) for r in clips for b in r["bounds"]]


def rank(es):
    return sum(e > 0 for e in es), sorted(es)[int(.9 * (len(es) - 1))]


def line(name, es):
    es = sorted(es)
    n = len(es)
    print(f"{name:34s} n={n:3d} in the gap {1 - sum(e > 0 for e in es) / n:4.0%}  within 0.25 s "
          f"{sum(e <= .25 for e in es) / n:4.0%}  p90 {es[int(.9 * (n - 1))]:5.2f}s  worst {es[-1]:5.2f}s")


data = [r for p in sys.argv[1:] for r in json.load(open(p, encoding="utf-8"))]
print(f"{len(data)} clips, {sum(len(r['bounds']) for r in data)} inner sentence ends")
line("today (interpolated)", today(data))
line("app setting", errs(data, APP))
best = min(GRID, key=lambda c: rank(errs(data, c)))
line(f"grid best {best}", errs(data, best))
for name, (a, b) in {"even->odd": (data[0::2], data[1::2]), "odd->even": (data[1::2], data[0::2])}.items():
    tuned = min(GRID, key=lambda c: rank(errs(a, c)))
    print(f"held out {name}:")
    line("  today", today(b))
    line("  app setting", errs(b, APP))
    line(f"  tuned on the other half {tuned}", errs(b, tuned))
