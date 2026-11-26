"""Vocatives: a speech line that addresses a cast member by name ('Arthas, I don't want...', '...prove it,
Jaina.') is almost never spoken BY that person. Detected at the start or the end of the quote."""
import re
from .passes2 import tokens

_Q = "“”\"'‘’"
_NAME = r"([A-Z][\w'’-]+(?:\s+[A-Z][\w'’-]+){0,2})"
START = re.compile(r"^[" + _Q + r"\s]*(?:(?:Oh|Ah|Well|Yes|No|Come|Please|Thank you|Thanks),?\s+)?" + _NAME + r"\s*[,!?.]")
END = re.compile(r",\s+(?:my\s+(?:dear|lord|lady|boy|girl)\s+)?" + _NAME + r"\s*[.!?,…]*[" + _Q + r"\s]*$")


def addressed(text, cast, labels=None):
    """Canonical names of cast members the line addresses by name (exactly-one token match)."""
    forms = {}
    for m in cast:
        fs = [m["canonical_name"]] + list(m.get("aliases", [])) + ([labels[m["canonical_name"]]] if labels else [])
        forms[m["canonical_name"]] = {t for f in fs for t in tokens(f) if len(t) > 2}
    out = []
    for p in (START, END):
        mt = p.search(text)
        if not mt:
            continue
        tk = tokens(mt.group(1))
        hits = [n for n, fs in forms.items() if tk and tk <= fs]
        if len(hits) == 1 and hits[0] not in out:
            out.append(hits[0])
    return out
