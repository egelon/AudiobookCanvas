"""Deterministic speech-tag resolver: a speech line directly followed by a narration that opens with
'<Name> <speech verb>' / '<speech verb> <Name>' (e.g. 'Lothar replied.', 'said Blackmoore', 'Arthas grumbled,')
is that Name's line. Reaction verbs (sighed, laughed, chuckled, gasped, groaned) are excluded: after a quote they mark the listener as often as the speaker. Names only (no pronouns): the model still decides everything else."""
import re
from .passes2 import tokens

VERBS = ("said", "says", "asked", "asks", "replied", "replies", "answered", "whispered", "murmured", "muttered",
         "shouted", "yelled", "cried", "called", "growled", "snapped", "grumbled", "sobbed", "added", "continued",
         "began", "hissed", "barked", "roared", "breathed", "insisted", "agreed",
         "admitted", "declared", "demanded", "exclaimed", "protested", "repeated", "responded", "retorted",
         "stammered", "spoke", "teased", "told", "urged", "warned", "wondered", "offered", "pressed", "intoned", "rumbled",
         "drawled", "mumbled", "pleaded", "screamed", "shrieked", "spat", "stated", "boomed")
_V = "|".join(VERBS)
_NAME = r"((?:[A-Z][\w'’-]+)(?:\s+[A-Z][\w'’-]+){0,2})"
PATS = [re.compile(r"^\s*" + _NAME + r"\s+(?:" + _V + r")\b"),            # 'Lothar replied.'
        re.compile(r"^\s*(?:" + _V + r")\s+" + _NAME + r"\b")]             # 'said Blackmoore'


def resolve(segs, cast, labels=None):
    """{segment index: canonical name} for speech lines with an explicit NAME tag right after them.
    The name must token-match exactly ONE cast person (by canonical/aliases/label)."""
    forms = {}
    for m in cast:
        fs = [m["canonical_name"]] + list(m.get("aliases", [])) + ([labels[m["canonical_name"]]] if labels else [])
        forms[m["canonical_name"]] = {t for f in fs for t in tokens(f) if len(t) > 2}
    out = {}
    for k, s in enumerate(segs):
        if s["kind"] != "SPEECH" or k + 1 >= len(segs) or segs[k + 1]["kind"] != "NARRATION":
            continue
        nxt = segs[k + 1]["text"]
        for p in PATS:
            mt = p.match(nxt)
            if not mt:
                continue
            tk = tokens(mt.group(1))
            hits = [n for n, fs in forms.items() if tk and tk <= fs]
            if len(hits) == 1:
                out[k] = hits[0]
            break
    return out


# A narration that is ONLY a speech tag ('Arthas said.', 'she said softly,', 'the orc growled.') between two
# speech lines: the same person goes on speaking (27 of 28 times in the reference, dev chunks). Subjects are
# explicit (case-sensitive names, pronouns, 'the X'); a tail with 'and' ('she said, and Arthas laughed.')
# brings in another actor, so it does not count.
PURE_TAG = re.compile(r"^\s*(?:[A-Z][\w'’-]+(?:\s+[A-Z][\w'’-]+){0,2}|[Hh]e|[Ss]he|[Tt]hey|[Ww]e|I|[Tt]he \w+(?: \w+)?)\s+(?:"
                      + _V + r")\b(?P<tail>[\w\s,’'-]{0,25})[.,]\s*$")
SAY_BEFORE = re.compile(r"\b(?:" + _V + r")\s*$", re.I)


def continuations(segs):
    """[(k, j)]: speech line k continues speech line j = k-2 across a pure tag at k-1."""
    out = []
    for k in range(2, len(segs)):
        if segs[k]["kind"] == "SPEECH" and segs[k - 1]["kind"] == "NARRATION" and segs[k - 2]["kind"] == "SPEECH":
            m = PURE_TAG.match(segs[k - 1]["text"])
            if m and not re.search(r"\band\b", m.group("tail")):
                out.append((k, k - 2))
    return out


def scare_quotes(segs, max_words=3):
    """Speech segments that are a quoted word or phrase inside a narration sentence: at most `max_words`
    words, no ? or !, and the narration before breaks off mid-phrase (ends in a letter: 'calling him',
    'chinks in the') but not on a speaking verb ('she whispered' + 'Run' is speech)."""
    out = []
    for k in range(1, len(segs)):
        if segs[k]["kind"] != "SPEECH" or segs[k - 1]["kind"] != "NARRATION":
            continue
        t, prev = segs[k]["text"], segs[k - 1]["text"]
        if (len(re.findall(r"\w+", t)) <= max_words and not re.search(r"[?!]", t)
                and re.search(r"[^\W\d_]\s*$", prev) and not SAY_BEFORE.search(prev)):
            out.append(k)
    return out


PRONOUN_TAG = re.compile(r"^\s*(?P<p>[Hh]e|[Ss]he)\s+(?:" + _V + r")\b")


def pronoun_tags(segs, speakers, cast, window=8):
    """{k: name}: a speech line directly followed by 'he said' / 'she whispered' goes to the ONE person of that
    gender among the speakers already assigned within +-window lines (the people in this conversation)."""
    gender = {m["canonical_name"]: m.get("gender", "unknown") for m in cast}
    out = {}
    for k, s in enumerate(segs):
        if s["kind"] != "SPEECH" or k + 1 >= len(segs) or segs[k + 1]["kind"] != "NARRATION":
            continue
        m = PRONOUN_TAG.match(segs[k + 1]["text"])
        if not m:
            continue
        want = "male" if m.group("p").lower() == "he" else "female"
        near = {speakers[j] for j in range(max(0, k - window), min(len(segs), k + window + 1))
                if segs[j]["kind"] == "SPEECH" and speakers[j] not in ("Narrator", "Unknown")}
        hits = [n for n in near if gender.get(n) == want]
        if len(hits) == 1:
            out[k] = hits[0]
    return out
