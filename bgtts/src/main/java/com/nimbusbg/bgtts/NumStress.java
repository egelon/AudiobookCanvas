package com.nimbusbg.bgtts;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** num_stress.NUM_STRESS: the fixed stress of the words the normalizer itself writes. */
final class NumStress
{
    private static final Map<String, Integer> TABLE;

    static
    {
        Map<String, Integer> m = new HashMap<>();
        for (int i = 0; i < BgTables.NUM_STRESS.length; i += 2)
        {
            m.put(BgTables.NUM_STRESS[i], Integer.parseInt(BgTables.NUM_STRESS[i + 1]));
        }
        TABLE = Collections.unmodifiableMap(m);
    }

    private NumStress()
    {
    }

    static Integer get(String word)
    {
        return TABLE.get(word);
    }
}
