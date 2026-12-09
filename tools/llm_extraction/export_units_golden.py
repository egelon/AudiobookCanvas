"""Expected sentence pieces for the app's unit cutter test (app/.../data/extraction/ChainUnitsTest.java).

The cases are synthetic sentences written for the test (no book text), one per script / rule of lab/units.py:
Latin with closing quotes and a lower-case continuation, Cyrillic with Bulgarian quotes and em-dashes, CJK (cut
without spaces), Arabic and Devanagari ends, the U+FFFD closer, odd whitespace (NBSP, ideographic space) and a
character outside the BMP (a surrogate pair in Java). Spans are CODE POINT offsets, as Python counts them.

python -I export_units_golden.py  ->  prints the Java array literal to paste into ChainUnitsTest.CASES."""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lab.units import sentence_pieces  # noqa: E402

CASES = [
    # Latin: plain cuts; a short first piece joins the next; a short middle piece joins the one before
    "The rain had not stopped for three whole days and nights. Water ran down the walls of the old mill into the yard. "
    "Then it stopped. The silence that followed was louder than any storm they had heard.",
    "Wait. The door opened slowly, and a tall man stepped inside without a single word. Nobody in the room moved.",
    # closing quotes after the end mark; '?!' run; ellipsis then lower case (no cut); abbreviation then lower case
    "She told them that it was finally \"over.\" But the bells of the old cathedral kept on ringing. "
    "Was it all a dream after the long night?! No, the floor was cold and hard under his bare feet. "
    "It was late... the fire had burned down to embers while the wind outside grew stronger by the hour. "
    "They met Mr. and Mrs. Hale at the gate. e.g. this lower-case start never cuts a sentence in two.",
    # Cyrillic: Bulgarian quotes and em-dash speech inside narration
    "Дъждът не спираше вече цели три дни и три нощи над селото. Водата се стичаше по стените на старата мелница. "
    "„Тръгваме веднага, преди да е станало твърде късно!“ Колата потегли рязко и моторът изрева над пътя. "
    "Вятърът виеше през цялата нощ над покривите. — Затворете прозорците веднага! — извика тя отчаяно.",
    # CJK: cut after the full stop without any space
    "雨はまだ降っていた。古い水車小屋の壁を伝って水が流れ落ち、庭へと広がっていった。遠くで犬が吠えたが、誰もその声に気づかなかった。"
    "夜が明けるまで、彼は窓のそばに座ったまま、外の音にじっと耳を澄ませていた。",
    "风越来越大了，窗户在框里嘎嘎作响，远处传来了教堂的钟声，一声接着一声！他站起来，走到门口，听着外面的声音，很久都没有说话。",
    "风越来越大了，窗户在旧木框里嘎嘎作响，远处山坡上的教堂传来了低沉的钟声，一声接着一声，在空旷的山谷里久久回荡着！"
    "他慢慢地站起来，穿过昏暗的房间走到门口，侧耳听着外面越来越近的马蹄声，很久都没有说一句话。",
    # Arabic question mark; Devanagari danda and double danda
    "كان المطر يهطل بغزارة على السطوح القديمة طوال الليل؟ نعم، ولم يتوقف حتى طلوع الفجر البعيد فوق التلال. "
    "ثم سمعوا صوت الأجراس من بعيد، يتردد في الوادي الصامت.",
    "बारिश तीन दिन से रुकी नहीं थी और गाँव की गलियाँ पानी से भर गई थीं। पुरानी चक्की की दीवारों से पानी बहकर आँगन में फैल रहा था॥ "
    "कोई भी अपनी जगह से नहीं हिला, सब चुपचाप बाहर की आवाज़ें सुनते रहे।",
    # U+FFFD closer (a mis-decoded curly quote); NBSP and ideographic space as the gap
    "The guard on the wall shouted at them to stop at once �Halt!� The gate slammed shut behind them with a crash.",
    "He looked up at the sky above the burning city walls. The sky was dark with smoke from the fires to the north."
    "　Ash fell on the roofs and the empty streets like grey snow.",
    # a character outside the BMP (a surrogate pair in Java) inside a piece and right at a cut
    "The 𝔘nicorn reared up on the hill above the sleeping village. 𝔘nder its hooves the stones "
    "struck sparks as it galloped off into the night air.",
    "No end mark at all in this narration piece that simply runs on and on without any sentence ending",
    "Tiny. Bits.",
    "Trailing space after the very last sentence of the piece here.   ",
    "",
]

rows = []
for text in CASES:
    spans = sentence_pieces(text)
    rows.append("        {" + json.dumps(text) + ", \"" + ";".join(f"{a},{b}" for a, b in spans) + "\"},")
print("\n".join(rows))
