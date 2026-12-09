package com.nimbusbg.audiobookcanvas.data.extraction;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The unit cutter matches the lab's {@code lab/units.py} exactly: the expected code-point spans are printed by
 * {@code tools/llm_extraction/export_units_golden.py} (synthetic sentences of every script the cutter knows; no
 * book text). Regenerate them there whenever the lab's cutter changes, and change {@link ChainUnits} to match.
 */
public class ChainUnitsTest
{
    private static final String[][] CASES = {
        {"The rain had not stopped for three whole days and nights. Water ran down the walls of the old mill into the yard. Then it stopped. The silence that followed was louder than any storm they had heard.", "0,58;58,131;131,198"},
        {"Wait. The door opened slowly, and a tall man stepped inside without a single word. Nobody in the room moved.", "0,108"},
        {"She told them that it was finally \"over.\" But the bells of the old cathedral kept on ringing. Was it all a dream after the long night?! No, the floor was cold and hard under his bare feet. It was late... the fire had burned down to embers while the wind outside grew stronger by the hour. They met Mr. and Mrs. Hale at the gate. e.g. this lower-case start never cuts a sentence in two.", "0,42;42,94;94,136;136,189;189,311;311,385"},
        {"\u0414\u044a\u0436\u0434\u044a\u0442 \u043d\u0435 \u0441\u043f\u0438\u0440\u0430\u0448\u0435 \u0432\u0435\u0447\u0435 \u0446\u0435\u043b\u0438 \u0442\u0440\u0438 \u0434\u043d\u0438 \u0438 \u0442\u0440\u0438 \u043d\u043e\u0449\u0438 \u043d\u0430\u0434 \u0441\u0435\u043b\u043e\u0442\u043e. \u0412\u043e\u0434\u0430\u0442\u0430 \u0441\u0435 \u0441\u0442\u0438\u0447\u0430\u0448\u0435 \u043f\u043e \u0441\u0442\u0435\u043d\u0438\u0442\u0435 \u043d\u0430 \u0441\u0442\u0430\u0440\u0430\u0442\u0430 \u043c\u0435\u043b\u043d\u0438\u0446\u0430. \u201e\u0422\u0440\u044a\u0433\u0432\u0430\u043c\u0435 \u0432\u0435\u0434\u043d\u0430\u0433\u0430, \u043f\u0440\u0435\u0434\u0438 \u0434\u0430 \u0435 \u0441\u0442\u0430\u043d\u0430\u043b\u043e \u0442\u0432\u044a\u0440\u0434\u0435 \u043a\u044a\u0441\u043d\u043e!\u201c \u041a\u043e\u043b\u0430\u0442\u0430 \u043f\u043e\u0442\u0435\u0433\u043b\u0438 \u0440\u044f\u0437\u043a\u043e \u0438 \u043c\u043e\u0442\u043e\u0440\u044a\u0442 \u0438\u0437\u0440\u0435\u0432\u0430 \u043d\u0430\u0434 \u043f\u044a\u0442\u044f. \u0412\u044f\u0442\u044a\u0440\u044a\u0442 \u0432\u0438\u0435\u0448\u0435 \u043f\u0440\u0435\u0437 \u0446\u044f\u043b\u0430\u0442\u0430 \u043d\u043e\u0449 \u043d\u0430\u0434 \u043f\u043e\u043a\u0440\u0438\u0432\u0438\u0442\u0435. \u2014 \u0417\u0430\u0442\u0432\u043e\u0440\u0435\u0442\u0435 \u043f\u0440\u043e\u0437\u043e\u0440\u0446\u0438\u0442\u0435 \u0432\u0435\u0434\u043d\u0430\u0433\u0430! \u2014 \u0438\u0437\u0432\u0438\u043a\u0430 \u0442\u044f \u043e\u0442\u0447\u0430\u044f\u043d\u043e.", "0,59;59,108;108,161;161,209;209,306"},
        {"\u96e8\u306f\u307e\u3060\u964d\u3063\u3066\u3044\u305f\u3002\u53e4\u3044\u6c34\u8eca\u5c0f\u5c4b\u306e\u58c1\u3092\u4f1d\u3063\u3066\u6c34\u304c\u6d41\u308c\u843d\u3061\u3001\u5ead\u3078\u3068\u5e83\u304c\u3063\u3066\u3044\u3063\u305f\u3002\u9060\u304f\u3067\u72ac\u304c\u5420\u3048\u305f\u304c\u3001\u8ab0\u3082\u305d\u306e\u58f0\u306b\u6c17\u3065\u304b\u306a\u304b\u3063\u305f\u3002\u591c\u304c\u660e\u3051\u308b\u307e\u3067\u3001\u5f7c\u306f\u7a93\u306e\u305d\u3070\u306b\u5ea7\u3063\u305f\u307e\u307e\u3001\u5916\u306e\u97f3\u306b\u3058\u3063\u3068\u8033\u3092\u6f84\u307e\u305b\u3066\u3044\u305f\u3002", "0,101"},
        {"\u98ce\u8d8a\u6765\u8d8a\u5927\u4e86\uff0c\u7a97\u6237\u5728\u6846\u91cc\u560e\u560e\u4f5c\u54cd\uff0c\u8fdc\u5904\u4f20\u6765\u4e86\u6559\u5802\u7684\u949f\u58f0\uff0c\u4e00\u58f0\u63a5\u7740\u4e00\u58f0\uff01\u4ed6\u7ad9\u8d77\u6765\uff0c\u8d70\u5230\u95e8\u53e3\uff0c\u542c\u7740\u5916\u9762\u7684\u58f0\u97f3\uff0c\u5f88\u4e45\u90fd\u6ca1\u6709\u8bf4\u8bdd\u3002", "0,61"},
        {"\u98ce\u8d8a\u6765\u8d8a\u5927\u4e86\uff0c\u7a97\u6237\u5728\u65e7\u6728\u6846\u91cc\u560e\u560e\u4f5c\u54cd\uff0c\u8fdc\u5904\u5c71\u5761\u4e0a\u7684\u6559\u5802\u4f20\u6765\u4e86\u4f4e\u6c89\u7684\u949f\u58f0\uff0c\u4e00\u58f0\u63a5\u7740\u4e00\u58f0\uff0c\u5728\u7a7a\u65f7\u7684\u5c71\u8c37\u91cc\u4e45\u4e45\u56de\u8361\u7740\uff01\u4ed6\u6162\u6162\u5730\u7ad9\u8d77\u6765\uff0c\u7a7f\u8fc7\u660f\u6697\u7684\u623f\u95f4\u8d70\u5230\u95e8\u53e3\uff0c\u4fa7\u8033\u542c\u7740\u5916\u9762\u8d8a\u6765\u8d8a\u8fd1\u7684\u9a6c\u8e44\u58f0\uff0c\u5f88\u4e45\u90fd\u6ca1\u6709\u8bf4\u4e00\u53e5\u8bdd\u3002", "0,56;56,101"},
        {"\u0643\u0627\u0646 \u0627\u0644\u0645\u0637\u0631 \u064a\u0647\u0637\u0644 \u0628\u063a\u0632\u0627\u0631\u0629 \u0639\u0644\u0649 \u0627\u0644\u0633\u0637\u0648\u062d \u0627\u0644\u0642\u062f\u064a\u0645\u0629 \u0637\u0648\u0627\u0644 \u0627\u0644\u0644\u064a\u0644\u061f \u0646\u0639\u0645\u060c \u0648\u0644\u0645 \u064a\u062a\u0648\u0642\u0641 \u062d\u062a\u0649 \u0637\u0644\u0648\u0639 \u0627\u0644\u0641\u062c\u0631 \u0627\u0644\u0628\u0639\u064a\u062f \u0641\u0648\u0642 \u0627\u0644\u062a\u0644\u0627\u0644. \u062b\u0645 \u0633\u0645\u0639\u0648\u0627 \u0635\u0648\u062a \u0627\u0644\u0623\u062c\u0631\u0627\u0633 \u0645\u0646 \u0628\u0639\u064a\u062f\u060c \u064a\u062a\u0631\u062f\u062f \u0641\u064a \u0627\u0644\u0648\u0627\u062f\u064a \u0627\u0644\u0635\u0627\u0645\u062a.", "0,53;53,102;102,155"},
        {"\u092c\u093e\u0930\u093f\u0936 \u0924\u0940\u0928 \u0926\u093f\u0928 \u0938\u0947 \u0930\u0941\u0915\u0940 \u0928\u0939\u0940\u0902 \u0925\u0940 \u0914\u0930 \u0917\u093e\u0901\u0935 \u0915\u0940 \u0917\u0932\u093f\u092f\u093e\u0901 \u092a\u093e\u0928\u0940 \u0938\u0947 \u092d\u0930 \u0917\u0908 \u0925\u0940\u0902\u0964 \u092a\u0941\u0930\u093e\u0928\u0940 \u091a\u0915\u094d\u0915\u0940 \u0915\u0940 \u0926\u0940\u0935\u093e\u0930\u094b\u0902 \u0938\u0947 \u092a\u093e\u0928\u0940 \u092c\u0939\u0915\u0930 \u0906\u0901\u0917\u0928 \u092e\u0947\u0902 \u092b\u0948\u0932 \u0930\u0939\u093e \u0925\u093e\u0965 \u0915\u094b\u0908 \u092d\u0940 \u0905\u092a\u0928\u0940 \u091c\u0917\u0939 \u0938\u0947 \u0928\u0939\u0940\u0902 \u0939\u093f\u0932\u093e, \u0938\u092c \u091a\u0941\u092a\u091a\u093e\u092a \u092c\u093e\u0939\u0930 \u0915\u0940 \u0906\u0935\u093e\u091c\u093c\u0947\u0902 \u0938\u0941\u0928\u0924\u0947 \u0930\u0939\u0947\u0964", "0,67;67,125;125,191"},
        {"The guard on the wall shouted at them to stop at once \ufffdHalt!\ufffd The gate slammed shut behind them with a crash.", "0,62;62,109"},
        {"He looked up at the sky above the burning city walls.\u00a0The sky was dark with smoke from the fires to the north.\u3000Ash fell on the roofs and the empty streets like grey snow.", "0,54;54,111;111,170"},
        {"The \ud835\udd18nicorn reared up on the hill above the sleeping village. \ud835\udd18nder its hooves the stones struck sparks as it galloped off into the night air.", "0,62;62,142"},
        {"No end mark at all in this narration piece that simply runs on and on without any sentence ending", "0,97"},
        {"Tiny. Bits.", "0,11"},
        {"Trailing space after the very last sentence of the piece here.   ", "0,65"},
        {"", ""},
    };

    @Test
    public void sentencePiecesMatchTheLab()
    {
        for (String[] c : CASES)
        {
            List<String> got = new ArrayList<>();
            for (int[] s : ChainUnits.sentencePieces(c[0])) { got.add(s[0] + "," + s[1]); }
            List<String> want = c[1].isEmpty() ? new ArrayList<>() : Arrays.asList(c[1].split(";"));
            assertEquals(c[0], want, got);
        }
    }

    @Test
    public void unitsCarryTrimmedTextAndExactByteSpans()
    {
        // one line of narration, then a speech segment and narration on the next line; non-ASCII on both sides
        String line0 = "  The 𝔘nicorn reared up on the hill above the sleeping village. Its hooves struck sparks"
                + " from the stones as it galloped off.  ";
        String line1 = "„Спри веднага!“ Вятърът виеше през цялата нощ над покривите на селото.";
        String chunk = line0 + "\n" + line1;
        List<ChainSegment> segs = Arrays.asList(
                new ChainSegment(false, line0, 0, 0),
                new ChainSegment(true, "„Спри веднага!“", 1, line0.length() + 1),
                new ChainSegment(false, " Вятърът виеше през цялата нощ над покривите на селото.", 1,
                        line0.length() + 1 + "„Спри веднага!“".length()));
        List<ChainUnits.Unit> us = ChainUnits.of(chunk, segs);
        assertEquals(4, us.size());
        byte[] b = chunk.getBytes(StandardCharsets.UTF_8);
        String[] texts = {"The 𝔘nicorn reared up on the hill above the sleeping village.",
                "Its hooves struck sparks from the stones as it galloped off.", "„Спри веднага!“",
                "Вятърът виеше през цялата нощ над покривите на селото."};
        for (int k = 0; k < 4; k++)
        {
            ChainUnits.Unit u = us.get(k);
            assertEquals(String.format("U%03d", k), u.uid);
            assertEquals(texts[k], u.text);
            assertEquals(texts[k], new String(b, u.byteStart, u.byteEnd - u.byteStart, StandardCharsets.UTF_8));
        }
        assertEquals(1, us.get(2).inputLine);
        assertEquals(true, us.get(2).speech);
    }
}
