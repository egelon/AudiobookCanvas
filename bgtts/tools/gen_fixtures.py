"""Parity fixtures for the Java port of the bgmtts2 0.4.1 frontend (run with python -I).

usage: gen_fixtures.py WHEEL_DIR MODEL_DIR OUT_JSON CORPUS...
"""
import json
import sys
import traceback
import unicodedata

sys.path.insert(0, sys.argv[1])
import numpy as np  # noqa: E402
from bgmtts2 import tts as T  # noqa: E402
from bgmtts2.frontend import normalize as N  # noqa: E402
from bgmtts2.frontend import stress as S  # noqa: E402
from bgmtts2.frontend.text import normalize_text, text_to_ipa  # noqa: E402

tts = T.TTS(model_dir=sys.argv[2])
out_path = sys.argv[3]
texts = []
for f in sys.argv[4:]:
    texts += [l.rstrip('\n') for l in open(f, encoding='utf-8') if l.strip()]


def safe(fn):
    try:
        return {'ok': fn()}
    except BaseException as e:  # RecursionError, ValueError, AttributeError ...
        return {'error': type(e).__name__}


def preds_for(text):
    feats = S.prepare(text)
    preds = []
    fx = []
    for f in feats:
        if f is None:
            preds.append(None)
            fx.append(None)
            continue
        T_, Nw, V = len(f['ids']), f['Nw'], f['V']
        lg = tts._stress.run(['logits'], {
            'ids': np.array([f['ids']], np.int64), 'att': np.ones((1, T_), np.int64),
            'tok_word': np.array([f['tok_word']], np.int64),
            'chars': np.array(f['chars'], np.int64).reshape(Nw, f['L']),
            'vpos': np.array(f['vpos'], np.int64).reshape(Nw, V),
            'vmask': np.array(f['vmask'], bool).reshape(Nw, V), 'cap': np.array(f['cap'], np.float32)})[0]
        k = lg.reshape(Nw, V).astype(np.float64).argmax(1)
        preds.append([int(a) for a in k])
        fx.append({'ids': f['ids'], 'tok_word': f['tok_word'], 'chars': [c for r in f['chars'] for c in r],
                   'vpos': [c for r in f['vpos'] for c in r], 'vmask': [bool(c) for r in f['vmask'] for c in r],
                   'cap': f['cap'], 'Nw': Nw, 'L': f['L'], 'V': V})
    return fx, preds


def jobs_for(text, voice='woman'):
    segs, v, last = [], T._voice(voice), 0
    for m in T._VTAG.finditer(text):
        segs.append((v, text[last:m.start()]))
        v, last = T._voice(m.group(1)), m.end()
    segs.append((v, text[last:]))
    jobs = []
    for vi, s in segs:
        if not s.strip():
            continue
        s = N.alone_text(s) or s
        s = tts.stress_text(s.strip())
        jobs += [(x, vi) for x in T._sentences(s)]
    return jobs


cases = []
for text in texts:
    c = {'text': text}
    c['expand'] = safe(lambda: N.expand(unicodedata.normalize('NFC', text)))
    c['normtext'] = safe(lambda: normalize_text(text, stress=True, mark='grave', stress_fn=lambda w: None))
    pr = safe(lambda: preds_for(text))
    if 'ok' in pr:
        c['features'], c['preds'] = pr['ok']
    c['stressed'] = safe(lambda: tts.stress_text(text))
    jb = safe(lambda: jobs_for(text))
    if 'ok' in jb:
        jobs = []
        for s, vi in jb['ok']:
            j = {'sentence': s, 'voice': vi, 'ipa': safe(lambda: text_to_ipa(s))}
            if 'ok' in j['ipa']:
                ids = [0] + [tts._sym[ch] for ch in j['ipa']['ok'].replace('-', ' ') if ch in tts._sym]
                dur, h, t_en = tts._text.run(['dur', 'h', 't_en'], {'tokens': np.array([ids], np.int64),
                                                                     'voice': np.array([vi], np.int64)})
                j['ids'] = ids
                j['dur'] = [float(x) for x in dur.reshape(-1)]
                j['frames'] = [int(x) for x in tts._frames(ids, dur, 1.0, 1)]
                j['end_pause'] = 0.0
            jobs.append(j)
        c['jobs'] = jobs
    else:
        c['jobs_error'] = jb['error']
    cases.append(c)

# DSP on a fixed synthetic signal (speech-like: voiced harmonics + noise bursts + silence).
rng = np.random.default_rng(7)
n = 4000
t = np.arange(n) / T.SR
sig = (0.3 * np.sin(2 * np.pi * 180 * t) + 0.15 * np.sin(2 * np.pi * 360 * t)) * (t > 0.03) * (t < 0.13)
sig = sig + rng.normal(0, 0.2, n) * ((t > 0.09) & (t < 0.11))
sig = sig.astype(np.float32)
dsp = {'x': [float(v) for v in sig],
       'deess': [float(v) for v in T.de_ess(sig)],
       'gain': [[float(v) for v in T._gain(sig * 1.5, vi)] for vi in range(5)],
       'pausefit_q': [float(v) for v in T._pause_fit(sig, 'Какво?', 1.0)],
       'pausefit_dots': len(T._pause_fit(sig, 'Нещо…', 1.0)),
       'pausefit_quote': len(T._pause_fit(sig, 'Да!“ ', 1.0)),
       'pausefit_plain': len(T._pause_fit(sig, 'Да', 1.0))}

json.dump({'cases': cases, 'dsp': dsp}, open(out_path, 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
print(len(cases), 'cases;', sum('error' in c['stressed'] for c in cases), 'Python errors')
for c in cases:
    if 'error' in c['stressed'] or 'error' in c['expand']:
        print('  python error:', c['text'][:60], c['stressed'], c['expand'])
