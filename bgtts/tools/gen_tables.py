"""Regenerates BgTables.java from the bgmtts2 wheel (run with python -I).
usage: gen_tables.py WHEEL_DIR OUT_JAVA"""
import sys
sys.path.insert(0, sys.argv[1])
from bgmtts2.frontend.num_stress import NUM_STRESS
from bgmtts2.frontend import normalize as N
def lit(s):
    out=[]
    for ch in s:
        o=ord(ch)
        if 32<=o<127 and ch not in '"\\': out.append(ch)
        elif 0x410<=o<=0x44f: out.append(ch)
        else: out.append('\\u%04x'%o)
    return '"'+''.join(out)+'"'
lines=[]
lines.append('package com.nimbusbg.bgtts;\n')
lines.append('/**\n * Closed word tables of the bgmtts2 0.4.1 frontend, GENERATED from the Python package (num_stress.py\n * NUM_STRESS and normalize.py _SPOKEN) - regenerate, never edit by hand. Pairs: key, value.\n */')
lines.append('final class BgTables\n{\n    private BgTables()\n    {\n    }\n')
lines.append('    /** Word -> index of its stressed vowel (the words the normalizer itself writes). */')
lines.append('    static final String[] NUM_STRESS = {')
items=list(NUM_STRESS.items())
for i in range(0,len(items),4):
    lines.append('            '+' '.join(f'{lit(k)}, "{v}",' for k,v in items[i:i+4]))
lines.append('    };\n')
lines.append('    /** Written number words -> their spoken forms (normalize.py _SPOKEN). */')
lines.append('    static final String[] SPOKEN = {')
items=list(N._SPOKEN.items())
for i in range(0,len(items),3):
    lines.append('            '+' '.join(f'{lit(k)}, {lit(v)},' for k,v in items[i:i+3]))
lines.append('    };\n}')
open(sys.argv[2],'w',encoding='utf-8').write('\n'.join(lines)+'\n')
print(len(NUM_STRESS), len(N._SPOKEN))
