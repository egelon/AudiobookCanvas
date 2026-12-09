"""Pause-snapping trial: where does a sentence that ends INSIDE a voiced line really end in its clip?

<venv with faster-whisper, numpy, av>/python collect.py <lab_dir> <clip_dir> <db.sqlite> <project_ids,comma> <out.json> [max_lines]

Inputs come from the phone (never commit them: book text): the clips under
`files/<audiobook folder>/clip_*.mp3` (adb pull) and a copy of the app database (`run-as ... cat databases/...`,
with its -wal and -shm).

1. Lines of the project (characterLine), multi-sentence ones only (the lab's own cutter, lab/units.py).
2. Each clip transcribed with word timestamps (faster-whisper); a clip is paired with the line whose text it
   matches best (no app change needed: clip names are hashes).
3. Ground truth: the end of each inner sentence = the end of its last word in the transcript.
4. Placements compared: the app today (time interpolated by bytes inside the line) and pause snapping (frame
   RMS of the clip, pauses below a threshold for a minimum length, the nearest / longest pause in a window).
Writes the per-boundary data to out.json (no text: loudness frames and times) for score.py.
"""
import difflib, glob, json, os, re, sqlite3, sys, unicodedata

import av
import numpy as np

lab, clip_dir, db, pids, out = sys.argv[1], sys.argv[2], sys.argv[3], [int(x) for x in sys.argv[4].split(",")], sys.argv[5]
max_lines = int(sys.argv[6]) if len(sys.argv) > 6 else 10**9
sys.path.insert(0, lab)
os.environ.setdefault("LAB_BOOK", "book1")
from lab.units import sentence_pieces  # noqa: E402

SR = 16000


def norm(s):
    """Letters and digits only, lower case, with a map back to the source index."""
    keep, idx = [], []
    for i, ch in enumerate(s):
        if unicodedata.category(ch)[0] in "LN":
            keep.append(ch.lower())
            idx.append(i)
    return "".join(keep), idx


def decode(path):
    c = av.open(path)
    rs = av.AudioResampler(format="flt", layout="mono", rate=SR)
    chunks = []
    for frame in c.decode(audio=0):
        for f in rs.resample(frame):
            chunks.append(f.to_ndarray().reshape(-1))
    for f in rs.resample(None):
        chunks.append(f.to_ndarray().reshape(-1))
    c.close()
    return np.concatenate(chunks) if chunks else np.zeros(0, np.float32)


con = sqlite3.connect(db)
rows = con.execute("SELECT id, start_offset, end_offset, character_name, line FROM characterLine "
                   "WHERE project_id IN (%s) ORDER BY start_offset" % ",".join("?" * len(pids)), pids).fetchall()
multi = []
for lid, s, e, who, text in rows:
    if not text:
        continue
    pieces = sentence_pieces(text)
    if len(pieces) >= 2:
        multi.append({"id": lid, "start": s, "end": e, "who": who, "text": text, "pieces": pieces})
print(f"{len(rows)} lines, {len(multi)} with 2+ sentences", flush=True)
multi = multi[:max_lines]

from faster_whisper import WhisperModel  # noqa: E402
model = WhisperModel("small", device="cpu", compute_type="int8")

clips = sorted(glob.glob(os.path.join(clip_dir, "clip_*.mp3")))
targets = {m["id"]: norm(m["text"])[0] for m in multi}
# Cheap pairing first: clip duration vs expected; then transcribe and match by text.
results = []
used = set()
for path in clips:
    if len(used) == len(multi):
        break
    audio = decode(path)
    if len(audio) < SR * 2:
        continue  # a multi-sentence line is never under 2 s
    segs, info = model.transcribe(audio, word_timestamps=True, vad_filter=False, beam_size=1)
    words = [w for sg in segs for w in (sg.words or [])]
    hyp = "".join(w.word for w in words)
    hn, _ = norm(hyp)
    best, best_r = None, 0.0
    for m in multi:
        if m["id"] in used:
            continue
        r = difflib.SequenceMatcher(None, hn, targets[m["id"]], autojunk=False).ratio()
        if r > best_r:
            best, best_r = m, r
    if best is None or best_r < 0.75:
        continue
    used.add(best["id"])
    # word end times on the line's normalised characters
    tn, tidx = norm(best["text"])
    wpos = []  # (hyp_norm_end_index, word_end_s)
    acc = 0
    for w in words:
        n, _ = norm(w.word)
        acc += len(n)
        if n:
            wpos.append((acc, w.end, w.start))
    sm = difflib.SequenceMatcher(None, hn, tn, autojunk=False)
    h2t = {}
    for a, b, size in sm.get_matching_blocks():
        for k in range(size):
            h2t[a + k] = b + k
    bounds = []
    text = best["text"]
    nbytes = len(text.encode("utf-8"))
    for (a, b) in best["pieces"][:-1]:
        # last letter of this sentence, in normalised target coordinates
        last = max((j for j, src in enumerate(tidx) if src < b), default=None)
        if last is None:
            continue
        gt, nxt = None, None
        for k, (hend, wend, wstart) in enumerate(wpos):
            t_last = h2t.get(hend - 1)
            if t_last is not None and t_last >= last:
                gt = wend
                nxt = wpos[k + 1][2] if k + 1 < len(wpos) else None
                break
        if gt is None:
            continue
        byte_cut = len(text[:b].encode("utf-8"))
        bounds.append({"gt_end_s": gt, "gt_next_start_s": nxt, "frac_bytes": byte_cut / nbytes,
                       "chars_after": len(text) - b})
    # frame RMS, 10 ms
    hop = SR // 100
    nfr = len(audio) // hop
    rms = np.sqrt(np.mean(audio[: nfr * hop].reshape(nfr, hop) ** 2, axis=1) + 1e-12)
    results.append({"line": best["id"], "match": round(best_r, 3), "dur_s": len(audio) / SR, "clip": os.path.basename(path),
                    "rms_db": [round(float(x), 2) for x in 20 * np.log10(rms)], "bounds": bounds,
                    "lang": info.language})
    print(f"{os.path.basename(path)} -> line {best['id']} ({best_r:.2f}, {info.language}), {len(bounds)} inner ends",
          flush=True)
json.dump(results, open(out, "w", encoding="utf-8"))
print(f"paired {len(results)} clips, {sum(len(r['bounds']) for r in results)} inner sentence ends")
