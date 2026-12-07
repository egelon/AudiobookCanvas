package com.nimbusbg.bgtts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/** A book's own "[мъж]" never switches the voice once {@link BgTtsEngine#withoutVoiceTags} ran. */
public class VoiceTagTest
{
    @Test
    public void tagsSwitchTheVoice_untilNeutralized() throws Exception
    {
        BgTtsEngine engine = BgTtsEngine.frontendOnly(TestData.load());
        // One-vowel words only: the frontend-only engine has no stress model to ask.
        String text = "Тя спа в сън. [мъж] Той спа с кон.";

        List<BgTtsEngine.Job> tagged = engine.jobs(text, 0);
        boolean switched = false;
        for (BgTtsEngine.Job j : tagged)
        {
            switched |= j.voice == 1;
        }
        assertTrue("the raw tag switches to the man's voice", switched);

        String plain = BgTtsEngine.withoutVoiceTags(text);
        assertFalse(plain.contains("["));
        for (BgTtsEngine.Job j : engine.jobs(plain, 2))
        {
            assertEquals(2, j.voice);
        }
    }

    @Test
    public void voiceIndex_coversTheCatalog()
    {
        for (int i = 0; i < BgTtsEngine.VOICES.size(); i++)
        {
            assertEquals(i, BgTtsEngine.voiceIndex(BgTtsEngine.VOICES.get(i)));
        }
        assertEquals(-1, BgTtsEngine.voiceIndex("../x"));
    }
}
