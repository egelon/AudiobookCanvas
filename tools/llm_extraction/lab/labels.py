"""Short, unique speaker labels for grammar-constrained choice lists.

Why: an enum is decoded token by token, and the model starts writing a character the way the text names
them ('Arthas', 'Jaina'). With canonical values like 'Prince Arthas Menethil' / 'Lady Jaina Proudmoore' the
grammar then forces that prefix onto an UNRELATED value ('Arthas's Governess', 'Jorum Balnir').
So each person gets the label the chunk itself uses most, unique and never a prefix of another label."""
import re

_SKIP = {"the", "a", "an", "of", "prince", "princess", "king", "queen", "lord", "lady", "sir", "elder", "captain",
         "unnamed", "mr", "mrs", "miss", "madame", "master", "archmage", "high", "general", "commander", "dame", "ii", "iii"}


_ASCII_TOK = r"[A-Za-z][A-Za-z'\-]*"
# unicode=True: any letters, and the typographic apostrophe stays inside a name (Kael’thas would
# otherwise split into 'Kael' + 'thas' and the person could end up labelled 'thas').
_UNI_TOK = r"[^\W\d_](?:[^\W\d_]|['’\-])*"


_PRONOUNS = {"i", "me", "you", "he", "him", "his", "she", "her", "hers", "it", "its", "we", "us", "they", "them",
             "their", "my", "your", "our"}


def _candidates(m, unicode=False):
    forms = [m["canonical_name"]] + [a for a in m.get("aliases", []) if a]
    out = []
    for f in forms:
        for t in re.findall(_UNI_TOK if unicode else _ASCII_TOK, f):
            # A possessive ('Arthas's Governess') names SOMEONE ELSE: never a label candidate.
            if t.lower().endswith(("'s", "’s")) or t.lower() in _SKIP or len(t) <= 2 or t in out:
                continue
            if unicode == "names" and t.lower() in _PRONOUNS:  # 'She reminded him...' given as an alias
                continue
            out.append(t)
    if unicode == "names" and any(t[:1].isupper() for t in out):
        # "names": a person with a name gets only capitalised words - a descriptive alias ('the lady you
        # choose to make your queen', 'this prince and mage') must not make 'you' / 'and' the label. A person
        # without one ("Jaina's chancellor") keeps the role words, so the label does not start with 'Jaina'.
        out = [t for t in out if t[:1].isupper()]
    for f in forms:
        # "names": a lowercase whole form ('she', 'the girl') only when the person has nothing capitalised
        if f not in out and (unicode != "names" or f[:1].isupper() or not any(o[:1].isupper() for o in out)):
            out.append(f)
    return out


def _counter(text, count):
    """How often the chunk uses a candidate. Default: lower-case substring count (book 1's tuning), which
    also finds 'Son' in 'person' and 'Watson'. "word" counts the candidate as written, as a whole word."""
    if count == "word":
        seen = {}

        def n(c):
            if c not in seen:
                seen[c] = len(re.findall(r"(?<!\w)" + re.escape(c) + r"(?!\w)", text))
            return seen[c]
        return n
    low = text.lower()
    return lambda c: low.count(c.lower())


def make_labels(cast, text, unicode=False, count=None):
    """canonical name -> label. Most-mentioned candidate first; unique; no label a prefix of another."""
    n = _counter(text, count)
    chosen = {}
    used = []

    def clash(lab):
        return any(lab == u or u.startswith(lab) or lab.startswith(u) for u in used) or lab in ("Narrator", "Unknown")
    owners = {}
    for m in cast:
        for c in _candidates(m, unicode):
            owners.setdefault(c.lower(), set()).add(m["canonical_name"])
    order = sorted(cast, key=lambda m: -max([n(c) for c in _candidates(m, unicode)] or [0]))
    for m in order:
        # A token shared by several people (a family name) is the last resort; then most mentioned first.
        cands = sorted(_candidates(m, unicode), key=lambda c: (len(owners[c.lower()]) > 1, -n(c)))
        lab = next((c for c in cands if not clash(c)), None)
        if lab is None:
            lab = next((c for c in [m["canonical_name"]] if not clash(c)), m["canonical_name"] + " (2)")
        chosen[m["canonical_name"]] = lab
        used.append(lab)
    return chosen
