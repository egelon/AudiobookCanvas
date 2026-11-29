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


# ================================================================ rules v2
# Same three jobs as above, re-cut against PDNC's human labels (28 novels, LEDGER): the v1 rules were shaped
# on book 1 alone. Text cues only - the app's chunk lines keep no paragraph breaks.
_HON = "Mr|Mrs|Ms|Dr|St|Mme|Mlle|Rev|Col|Capt|Gen|Prof|Lt|Sgt|Hon|Messrs"
_WORD2 = r"(?:(?:" + _HON + r")\.|[A-Z][\w'’-]+)"                       # 'Bennet', or an abbreviated title 'Mr.'
_NAME2 = r"((?:[Tt]he\s+)?" + _WORD2 + r"(?:\s+" + _WORD2 + r"){0,2})"   # 'Lothar', 'Mr. Bennet', 'the Mock Turtle'
NAME_FIRST = re.compile(r"^\s*" + _NAME2 + r"\s+(?:" + _V + r")\b")                 # 'Lothar replied.'
VERB_FIRST = re.compile(r"^\s*(?:" + _V + r")\s+" + _NAME2 + r"(?![\w'’-])")       # 'said the Mouse'
_ENDS_COMMA = re.compile(r",[\s\"'”’»]*$")       # the quote stops on a comma: its sentence goes on in the tag
_PUNCT_NEXT = re.compile(r"^\s*[.,;:!?]")        # nothing between the verb and the punctuation
_SENTENCE_END = re.compile(r"[.!?]\s*$")
_LETTER = re.compile(r"[^\W\d_]")
_GENDERED = {"mr", "mrs", "ms", "miss", "mme", "mlle", "madame", "lady", "lord", "sir"}


def _form(f):
    """A name as written, for whole-form comparison: 'Mr. Bennet' = 'mr bennet', 'The Mouse' = 'mouse'."""
    f = re.sub(r"\s+", " ", f.replace(".", " ").replace("’", "'")).strip().lower()
    return f[4:] if f.startswith("the ") else f


def _who(raw, exact, toks):
    """The ONE person a tag's name means, else None. A whole-form match ('Mrs. Bennet') beats name words,
    which cannot tell her from 'Mr. Bennet'; a bare word ('John') must not fit a second person's name words."""
    form = _form(raw)
    words = form.split(" ")
    ex = exact.get(form, [])
    tk = tokens(raw)
    hits = [n for n, fs in toks.items() if tk and tk <= fs]
    if len(ex) == 1 and (len(words) > 1 or all(h == ex[0] for h in hits)):
        return ex[0]
    if not ex and len(hits) == 1 and not (set(words) & _GENDERED):
        return hits[0]
    return None


def resolve2(segs, cast, labels=None):
    """{segment index: canonical name} for a speech line with a NAME tag right after it.
    'said Name' always counts (PDNC 99.6%). 'Name said' counts when the quote stops on a comma, or when the
    punctuation follows the verb at once and the narration ends its sentence: 'Name began to think ...' is
    narrative, and 'Name said,' / 'Name said:' after a finished quote introduces the NEXT quote."""
    exact, toks = {}, {}
    for m in cast:
        fs = [m["canonical_name"]] + list(m.get("aliases", [])) + ([labels[m["canonical_name"]]] if labels else [])
        for f in fs:
            who = exact.setdefault(_form(f), [])
            if m["canonical_name"] not in who:
                who.append(m["canonical_name"])
        toks[m["canonical_name"]] = {t for f in fs for t in tokens(f) if len(t) > 2}
    out = {}
    for k, s in enumerate(segs):
        if s["kind"] != "SPEECH" or k + 1 >= len(segs) or segs[k + 1]["kind"] != "NARRATION":
            continue
        nxt = segs[k + 1]["text"]
        mt = VERB_FIRST.match(nxt)
        if not mt:
            mt = NAME_FIRST.match(nxt)
            if not mt:
                continue
            if not _ENDS_COMMA.search(s["text"]) and not (_PUNCT_NEXT.match(nxt[mt.end():])
                                                           and _SENTENCE_END.search(nxt)):
                continue
        who = _who(mt.group(1), exact, toks)
        if who:
            out[k] = who
    return out


_SUBJ2 = (r"(?:(?:[Tt]he\s+)?" + _WORD2 + r"(?:\s+" + _WORD2 + r"){0,2}|[Hh]e|[Ss]he|[Tt]hey|[Ww]e|I"
          r"|(?:[Tt]he|[Hh]is|[Hh]er|[Mm]y) \w+(?: \w+)?)")
PURE_TAG2 = re.compile(r"^\s*(?:" + _SUBJ2 + r"\s+(?:" + _V + r")|(?:" + _V + r")\s+" + _SUBJ2 + r")(?![\w'’-])"
                       r"(?P<tail>[\w\s,’'-]{0,25}),\s*$")


def continuations2(segs):
    """[(k, j)]: speech line k carries on the SENTENCE of speech line j = k-2 across a pure tag that ends in a
    comma ('"Well," he said, "that is all."'): the first quote stops on a comma or the second starts in lower
    case (PDNC 99.7%). A tag that ends in a full stop is left to the model: the next quote is the same
    speaker only 61% of the time, and the text cannot say whether a new paragraph started."""
    out = []
    for k in range(2, len(segs)):
        if segs[k]["kind"] == "SPEECH" and segs[k - 1]["kind"] == "NARRATION" and segs[k - 2]["kind"] == "SPEECH":
            m = PURE_TAG2.match(segs[k - 1]["text"])
            if not m or re.search(r"\band\b", m.group("tail")):
                continue
            first = _LETTER.search(segs[k]["text"])
            if _ENDS_COMMA.search(segs[k - 2]["text"]) or (first and first.group().islower()):
                out.append((k, k - 2))
    return out


def rules_for(opts):
    """(name-tag rule, continuation rule) a variant's options select: override_tags / continue_tags = 2 pick
    the v2 rules, any other true value the v1 rules."""
    return (resolve2 if opts.get("override_tags") == 2 or opts.get("prefill_tags") == 2 else resolve,
            continuations2 if opts.get("continue_tags") == 2 else continuations)
