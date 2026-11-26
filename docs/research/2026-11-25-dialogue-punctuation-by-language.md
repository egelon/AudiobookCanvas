# Dialogue punctuation in literary prose, by language

Research date: 2026-11-25. Purpose: input for rewriting the deterministic speech/narration splitter so that it handles all 31 languages of the TTS model.

## 1. Introduction and how to read this file

For each language this file records how direct speech is marked in published fiction, how the narrator's speech tag ("she said") is delimited, how speech ends, and what a parser cannot decide from punctuation alone.

Terms used throughout:

- **Speech**: words a character says aloud. **Tag**: the narrator's attribution or comment attached to the speech ("said he", "he stood up"). **Narration**: everything that is not speech, tags included.
- **Quote convention**: speech is enclosed by an opening and a closing mark.
- **Dash convention**: speech is introduced by a dash at the start of a paragraph and has no closing mark; it ends at the end of the paragraph or where a tag begins.
- **Spaced dash**: a dash with a space on both sides in mid-line, and a space after it at paragraph start.

Evidence labels:

- Examples without a marker are taken from the cited sources.
- Examples marked **†** were constructed for this file by applying the cited rule; they are not quotations from a source.
- **[unconfirmed]** marks a statement that could not be verified from a fetched source during this research. All such items are collected in section 5.

Code points are given once per language section and collected in section 4.2.

## 2. Summary table

| Language | Code | Dominant in modern fiction | Alternatives | Marks (code points) |
|---|---|---|---|---|
| English | en | Paired quotes: “ ” (US), ‘ ’ (UK) | The other pair as inner level; straight " '; dash (Joyce), rare | “ U+201C ” U+201D; ‘ U+2018 ’ U+2019; " U+0022; ' U+0027; — U+2014 / ― U+2015 |
| Korean | ko | “ ” for speech, ‘ ’ for thoughts | 「」 『』 (vertical or older print); 《》 〈〉 (North Korea) | “ ” ‘ ’; 「 U+300C 」 U+300D; 『 U+300E 』 U+300F; 《 U+300A 》 U+300B |
| Japanese | ja | 「」 | 『』 nested; （） for thoughts [unconfirmed]; “ ” rare | 「 」 『 』; （ U+FF08 ） U+FF09 |
| Arabic | ar | No single standard: “ ” or " ", « », and line-initial dash all in use | — | “ ” " « U+00AB » U+00BB; - U+002D, – U+2013, — U+2014 |
| Bulgarian | bg | Dash at paragraph start, spaced: – (official) or — | „ “ for inline speech, thoughts, quotations | – U+2013; — U+2014; „ U+201E “ U+201C; « » rare |
| Czech | cs | „ “ | » «; dash [unconfirmed in the norm] | „ “; ‚ U+201A ‘ U+2018; » « ; › U+203A ‹ U+2039 |
| Danish | da | » « and „ “ (both standard in books); – dash also common | ” ”, “ ”, " " | » «; „ “; ” ”; – U+2013 |
| German | de | „ “ ; » « common in novels | « » (Switzerland, Liechtenstein); " " | „ “ ‚ ‘; » « › ‹; « » ‹ › |
| Greek | el | Dash at paragraph start (– or — / ―) | « » with “ ” nested | – — ― U+2015; « »; “ ” |
| Spanish | es | Raya — attached to the following word | « » or “ ” for thoughts, quotations, inline speech | — U+2014; « » “ ” ‘ ’ |
| Estonian | et | „ “ | Dash [unconfirmed]; " " | „ “; « » nested |
| Finnish | fi | Both in common use: ” ” and dash – | » » | ” U+201D (both sides); ’ U+2019; » (both sides); – U+2013 |
| French | fr | Dash — alone (increasingly), or « » around the whole exchange with — per reply | – in place of —; “ ” ; ‹ › nested | — U+2014; – U+2013; « » with U+00A0 / U+202F inside |
| Hindi | hi | " " / “ ” | ' ' / ‘ ’ inner; dash after speaker or tag [unconfirmed] | “ ” " ‘ ’ '; — U+2014; । U+0964 |
| Croatian | hr | Both in print: „ ” and dash – | » « | „ U+201E ” U+201D; » «; ‘ ’; – U+2013 |
| Hungarian | hu | Dash – , spaced | „ ” for quotations, » « nested | – U+2013; „ ”; » « |
| Indonesian | id | “ ” / " " | ‘ ’ / ' ' inner | “ ” " ‘ ’ ' |
| Italian | it | Three coexisting systems chosen per publisher: « », “ ”, dash – / — | — | « »; “ ”; – U+2013; — U+2014 |
| Lithuanian | lt | Dash – for dialogue | „ “ for inline speech and quotations | – U+2013; „ “; ‚ ‘ |
| Latvian | lv | Dash — / – (usual in print) and quotes | „ ” , “ ” , " " ; « » nested | — – ; „ ” “ ” " |
| Dutch | nl | ‘ ’ in novels | “ ” ; „ ” (traditional); ' " | ‘ ’; “ ”; „ ”; ‚ ’ |
| Polish | pl | Dash – or —, spaced | „ ” for quotations and thoughts; » « / « » nested | – — ; „ ”; » « |
| Portuguese | pt | Dash — (travessão), spaced, in both pt-PT and pt-BR | « » (pt-PT), “ ” (pt-BR) | — U+2014; – ; « » “ ” ‘ ’ |
| Romanian | ro | Dash — / – at paragraph start | „ ” ; « » nested | — – ― ; „ ”; « » |
| Russian | ru | Dash —, spaced, at paragraph start | « » for inline speech; „ “ nested | — U+2014; « »; „ “ |
| Slovak | sk | „ “ | Dash; » « | „ “; ‚ ‘; » « |
| Slovene | sl | » « | „ “ ; dash [unconfirmed] | » «; „ “; ‚ ‘ |
| Swedish | sv | Both: dash – and ” ” | » » (or » «) | – U+2013; ” (both sides); ’; » |
| Turkish | tr | Both: dash — / – at line start, and “ ” | « » rare | — – ; “ ” ‘ ’ |
| Ukrainian | uk | Dash —, spaced, at paragraph start | « » inline; “ ” / „ “ nested | — ; « »; “ ” „ “ |
| Vietnamese | vi | Dash – / — at line start (after a colon line) and “ ” / " " | « » rare | – — - ; “ ” " |

## 3. Languages

### 3.1 English (en)

**Conventions**

1. Double quotes “ ” (U+201C, U+201D), inner level ‘ ’ (U+2018, U+2019). Standard in the US and Canada.
2. Single quotes ‘ ’ outer, “ ” inner. Usual in UK, Irish and South African book publishing; double is common in UK journalism.
3. Straight " (U+0022) and ' (U+0027) in typed and plain-text material.
4. Quotation dash (— U+2014 or ― U+2015) at paragraph start with no closing mark; used by a few authors (Joyce). Rare.

**Tag placement.** The quote is closed before the tag and reopened after it. US style puts the comma or period inside the closing mark; UK style puts it inside only when it belongs to the speech, but in fiction the comma before the first closing mark is normally inside too. A period of the speech becomes a comma when a tag follows. ? and ! stay inside.

**Multi-paragraph speech.** Each paragraph opens with an opening mark; only the last paragraph has a closing mark. A parser must therefore accept a paragraph that opens a quote and never closes it, and treat the next paragraph's opening mark as a continuation by the same speaker.

**Ambiguities.** ’ U+2019 is both the closing single quote and the apostrophe (don’t, dogs’, ’Twas, rock ’n’ roll). Software "smart quotes" often turn a leading apostrophe into ‘ U+2018. Scare quotes, titles of short works and nicknames (Nat “King” Cole) use the same marks as speech. With the dash convention (Joyce) the tag is not delimited at all: «― O saints above! Miss Douce said, sighed above her jumping rose.»

**Examples**

- “I’m leaving.” † (speech only)
- "Hello, world," she said. (speech + tag)
- “Today,” said Cinderella, “I feel free from care and anxiety.” (speech + tag + speech)
- ‘I’m leaving,’ she said. ‘Don’t wait up.’ † (UK single quotes; second sentence resumed)
- 'Hal said, "Good morning, Dave,"' recalled Frank. (nested)

**Sources**

- https://en.wikipedia.org/wiki/Quotation_marks_in_English
- https://en.wikipedia.org/wiki/Quotation_mark (summary table; "Quotation dash")
- https://en.wikipedia.org/wiki/Dash

### 3.2 Korean (ko)

**Conventions**

1. South Korea, horizontal text: 큰따옴표 “ ” (U+201C, U+201D) for dialogue and direct quotation; 작은따옴표 ‘ ’ (U+2018, U+2019) for words spoken in the mind (thoughts, monologue) and for a quotation inside a quotation.
2. Vertical text and some older print: 겹낫표 『 』 in the role of “ ” and 낫표 「 」 in the role of ‘ ’. In current horizontal South Korean orthography 『 』 and 「 」 mark titles of works, so in horizontal text they are usually not speech.
3. North Korea: 《 》 (U+300A, U+300B) for quoted speech and titles, 〈 〉 (U+3008, U+3009) nested.

**Tag placement.** The tag follows the closing mark and is attached by a quotative particle (라고, 하고) or follows directly; the sentence-final mark of the speech is inside the quote. A tag before the speech normally ends in a colon or comma or simply precedes a line break. Dialogue lines are commonly set as separate paragraphs with no tag.

**Ambiguities.** ‘ ’ is thought, not speech, but it is also the inner quote and an emphasis mark. 줄표 ― exists in the orthography but no rule for using it as a dialogue dash was found [unconfirmed that it is ever used for dialogue]. Web fiction uses straight " and '.

**Examples** (all †)

- “어디 가니?” (Where are you going?)
- “어디 가니?” 하고 어머니가 물었다. (… asked Mother.)
- “알았어.” 그가 말했다. “내일 갈게.” (“Okay,” he said. “I’ll go tomorrow.”)
- ‘이제 끝났구나.’ 하고 생각했다. (‘So it is over,’ [he] thought. — thought, not speech)

**Sources**

- https://www.korean.go.kr/front/etcData/etcDataView.do?mn_id=46&etc_seq=431 (국립국어원 문장 부호 해설; via search summary of korean.go.kr pages)
- https://en.wikipedia.org/wiki/Korean_punctuation
- https://en.wikipedia.org/wiki/Quotation_mark (CJK section; summary table)

### 3.3 Japanese (ja)

**Conventions**

1. かぎ括弧 「 」 (U+300C, U+300D) for speech. Used in horizontal and vertical text; in vertical text the same code points are rendered rotated (the presentation forms ﹁ U+FE41 ﹂ U+FE42 ﹃ U+FE43 ﹄ U+FE44 may appear in converted files).
2. 二重かぎ括弧 『 』 (U+300E, U+300F) for a quotation inside 「 」, for titles of works, and sometimes for speech heard through a telephone or device.
3. （ ） (U+FF08, U+FF09) for unspoken thoughts in popular fiction [unconfirmed]; ―― (two U+2015 or two U+2014) for pauses and broken-off speech inside 「 」 [unconfirmed].

**Tag placement.** The tag follows the closing bracket, usually introduced by the particle と: 「…」と言った。 The sentence-final 。 (U+3002) is normally omitted before 」; the full stop comes after the tag. A dialogue line commonly occupies its own paragraph with no tag at all. No space is used inside the brackets.

**Multi-paragraph speech.** One 「 … 」 pair may span line breaks; there is no continuation mark.

**Ambiguities.** 『 』 and 「 」 also mark titles and emphasised terms inside narration. The katakana prolonged-sound mark ー (U+30FC) and the box-drawing ─ (U+2500) look like dashes and must not be treated as dialogue dashes. Western “ ” appear in some horizontal text.

**Examples**

- 「ワニは怖いですね」と言った。 ("Crocodiles are scary," [he] said.)
- 「行こう」 † (Let's go. — speech only)
- 「行こう」と彼は言った。「もう遅いから」 † ("Let's go," he said. "It's already late.")
- 「彼は『知らない』と言った」 † (nested: "He said 'I don't know'.")

**Sources**

- https://en.wikipedia.org/wiki/Japanese_punctuation
- https://www.japanesewithanime.com/2017/05/quotation-marks-japanese.html (period omitted before 」; nesting)
- https://www.w3.org/TR/2009/NOTE-jlreq-20090604/ (bracket typesetting; named in search results, not read in full)

### 3.4 Arabic (ar)

**Conventions.** There is no single standard; usage follows the author or publisher.

1. Quotation marks: “ ” (U+201C/U+201D), straight " (U+0022), or guillemets « » (U+00AB/U+00BB, listed as the Arabic quotation mark by Arabic punctuation guides and as primary in Wikipedia's table).
2. Dash at the start of the line for each turn of a two-person exchange, replacing the speakers' names. In practice typed as hyphen-minus - (U+002D), also – or —. Arabic guides call a long — rare in Arabic text.

**Tag placement.** The tag most naturally precedes the speech and ends in a colon: «قال أحمد: …». One Arabic novel-writing guide rejects the English order (quote first, then "said Ahmed"); translated fiction nevertheless uses it. Punctuation of the speech goes inside the quote marks. For speech over several paragraphs the same guide prescribes one opening mark at the start and one closing mark at the very end, with no mark at intermediate paragraph starts.

**Right-to-left considerations.** Text is stored in logical order, so the first-typed mark is the opening mark regardless of how it is displayed. « U+00AB and » U+00BB are mirrored by the bidi algorithm: in an RTL run U+00AB is still the logical opening mark but is drawn as ». “ U+201C and ” U+201D are not mirrored, so Arabic files contain both orders (opening U+201C … closing U+201D, and the reverse) depending on the keyboard and software. Arabic uses its own comma ، (U+060C), semicolon ؛ (U+061B) and question mark ؟ (U+061F). The tatweel ـ (U+0640) is a letter-stretching character, not a dash. (The mirroring statement comes from the Unicode character properties, not from a page fetched in this research.)

**Examples**

- أحمد قال: “أنا ذاهب إلى السوق.” (Ahmed said: "I am going to the market.")
- قال: «أنا ذاهب إلى السوق». † (He said: «I am going to the market».)
- التقى محمد صديقه خالدا، وقال له: / - كيف حالك؟ † (Muhammad met his friend Khalid and said to him: / - How are you? — first line from the source, reply line constructed)

**Sources**

- https://www.arapenz.com/novel-punctuation-rules
- https://www.diwanalarab.com/علامات-الترقيم-في.html
- https://en.wikipedia.org/wiki/Quotation_mark (summary table)

### 3.5 Bulgarian (bg)

**Conventions**

1. Dash at paragraph start. The Official Orthographic Dictionary (ОПР 2012, rule 131) and the Institute for Bulgarian Language prescribe a "long dash" followed by a space; the Institute's own examples print it as – (U+2013), and many books and sites use — (U+2014). Both must be accepted.
2. Quotes „ “ (U+201E, U+201C) for speech set inside a narrative paragraph, for thoughts and for quotations; inner level ‚ ‘ or ’ ’. « » is rare.

**Dash convention, in detail (ОПР 131)**

- Narration that introduces the speech ends in a colon if it contains a speech-introducing expression, otherwise in a period; the speech starts on a new line with dash + space.
- Tag after speech: speech, space, dash, space, tag in lower case. No comma before the dash; ? ! … of the speech are kept; a final period of the speech is dropped.
- Tag inserted inside one sentence of the speech: dash before and after the tag. If the sentence needs a comma at the break, the comma moves to after the tag, before the second dash (the comma may also be omitted).
- Tag between two sentences of the speech: tag in lower case, then period, then dash, then the second sentence.
- Narrator text that is an independent sentence stays on the same line, starts with a capital, is set off by a dash and ends with a period and a dash before the speech continues.

**Telling the dashes apart.** In a paragraph that starts with a dash, the first mid-line spaced dash opens the tag. A following dash preceded by `.` or `,` (", –" / ". –") resumes the speech. A dash preceded by a period and followed by a capitalised non-speech-verb sentence is an independent narrator sentence.

**Quote convention.** „Speech“, tag. / „Speech“, tag, „speech.“ ? and ! stay inside the closing mark.

**Examples**

- – Ще се раздвижим ли? – попита той. (Shall we stretch our legs? – he asked.)
- – Искаме да наемем лодката – заговори най-сетне човекът. – Нали може? (We want to hire the boat – the man said at last. – We can, can't we?)
- – Мисля, че съм малко влюбена – прошепна Ема, – но се страхувам да дам воля на чувствата си. (I think I'm a little in love – whispered Emma, – but I'm afraid to give way to my feelings.)
- Все още изплашена, тя каза строго: / – Как посмяхте да влезете тук? (Still frightened, she said sternly: / – How dared you come in here?)
- „Тихо“, прошепна Мария, „ще ни чуят.“ ("Quiet," whispered Maria, "they will hear us.")

**Sources**

- https://ibl.bas.bg/ezikovispravki/vaprosi/pri-tsitirane-i-pryaka-rech-10 (Institute for Bulgarian Language, citing ОПР 131.1, 131.4)
- https://www.zapetaya.com/оформяне-на-текст/пряка-реч (quotes ОПР rule 131.2–131.3.5 with examples)
- https://www.zapetaya.com/article/кавички
- https://en.wikipedia.org/wiki/Quotation_mark (Bulgarian section)

### 3.6 Czech (cs)

**Conventions**

1. „ “ (U+201E, U+201C), inner ‚ ‘ (U+201A, U+2018). Recommended by the Internetová jazyková příručka.
2. » « (U+00BB opening, U+00AB closing) and › ‹, mainly as inner level, occasionally as the main pair in books.
3. Dash – at paragraph start: mentioned in Czech typography handouts as a way to introduce direct speech; not found in the official handbook entry [unconfirmed].

**Tag placement.** Each stretch of speech has its own pair. The comma that replaces the period of the speech goes inside the closing mark: „…,“ řekl. ? and ! stay inside and no comma follows. Tag before speech ends in a colon.

**Ambiguities.** “ U+201C is the closing mark here. The handbook calls " and English “ ” incorrect, but plain-text e-books use them.

**Examples**

- Zeptal se ho: „Byls už v Grónsku?“ (He asked him: "Have you been to Greenland yet?")
- „Byls už v Grónsku?“ zeptal se ho. (… he asked him.)
- „Měl jsem velká očekávání,“ pravil Luboš, „ale už po prvních dnech jsem odhalil svou naivitu.“ ("I had great expectations," said Luboš, "but after the first days I saw how naive I was.")

**Sources**

- https://prirucka.ujc.cas.cz/?id=162
- https://en.wikipedia.org/wiki/Quotation_mark (summary table)
- https://is.muni.cz/el/phil/jaro2013/HIB0241/Strucna-pravidla-hladke-sazby.pdf (dash introducing direct speech; via search summary)

### 3.7 Danish (da)

**Conventions**

1. » « (U+00BB opening, U+00AB closing), inner › ‹.
2. „ “ (U+201E, U+201C), inner ‚ ‘. Danish Wikipedia describes » « as the typographic standard especially in non-fiction and „ “ especially in fiction; both occur in novels.
3. ” ” (U+201D both sides), “ ” and straight " ".
4. Replikstreg: dash – (U+2013) + space at the start of the line, no closing mark.

**Tag placement.** Quotes: the comma goes inside the closing mark: »…,« sagde N.N. Dash: the tag follows after a comma (or directly after ? or !) with no second dash.

**Telling the dashes apart.** With the dash convention the tag is not delimited by a dash; the end of the speech is the comma / ? / ! before the tag. How speech resumes after the tag on the same line (new dash or none) was not found in a source [unconfirmed]; expect both, as in Swedish.

**Ambiguities.** » « has the opposite orientation to French « ». ” as both opening and closing.

**Examples**

- »Jeg mener ikke, at det er en god beslutning,« sagde N.N. ("I do not think it is a good decision," said N.N.)
- – Jeg mener ikke, at det er en god beslutning, sagde N.N. (dash convention, same sentence)
- »Kom nu,« sagde hun, »vi skal af sted.« † ("Come on," she said, "we have to go.")

**Sources**

- https://da.wikipedia.org/wiki/Anførselstegn (redirects to "Citationstegn")
- https://en.wikipedia.org/wiki/Quotation_mark (summary table; notes 37–39 cite Retskrivningsregler § 58)

### 3.8 German (de)

**Conventions**

1. „ “ (U+201E, U+201C), inner ‚ ‘ (U+201A, U+2018). Standard in Germany and Austria.
2. » « (U+00BB opening, U+00AB closing), inner › ‹. Common in novels in Germany and Austria.
3. « » (U+00AB opening, U+00BB closing), inner ‹ ›, in Switzerland and Liechtenstein, set without inner spaces in German text.
4. Straight " " and ASCII >> << in plain text.

**Tag placement (Duden).** Each stretch of speech gets its own pair. Tag first: colon. Tag after: comma after the closing mark, and the period of the speech is dropped: „Das ist mir egal“, erklärte er. ? and ! stay inside and the comma still follows the closing mark: „Kommst du?“, fragte er. Inserted tag: enclosed in commas outside the marks.

**Multi-paragraph speech.** No rule was found in the sources [unconfirmed]; expect either one pair spanning paragraphs or an opening mark repeated at each paragraph.

**Ambiguities.** “ U+201C is the closing mark (opening in English). » « and Swiss « » use the same two characters in opposite roles, so orientation cannot be assumed from the language code alone.

**Examples**

- Er erklärte: „Das ist mir egal.“ (He declared: "I don't care.")
- „Das ist mir egal“, erklärte er.
- „Morgen“, versprach sie, „komme ich wieder.“ ("Tomorrow," she promised, "I'll come again.")
- »Morgen«, versprach sie, »komme ich wieder.« † (same in chevrons)
- Andreas fragte mich: „Hast du den Artikel ‚EU-Erweiterung‘ gelesen?“ (nested)

**Sources**

- https://www.duden.de/sprachwissen/rechtschreibregeln/anfuehrungszeichen
- https://de.wikipedia.org/wiki/Anführungszeichen
- https://en.wikipedia.org/wiki/Quotation_mark (German section)

### 3.9 Greek (el)

**Conventions**

1. Dash at the start of the paragraph for each turn of a dialogue: – (U+2013), — (U+2014) or ― (U+2015), followed by a space. No closing mark.
2. Εισαγωγικά « » (U+00AB, U+00BB), no inner spaces; nested level “ ” (traditionally ‟ ”), third level ‘ ’.

**Tag placement.** Quotes: the quote is closed before the tag and reopened after it, commas outside: «Ευτυχώς», μας είπε, «ήρθατε νωρίς». Dash: in the Wikipedia example the tag follows the speech with no dash and no comma after the question mark: «― Μιλάει σοβαρά; ρώτησε την Μαρία.» Whether modern publishers also set the tag off with a comma or with a second dash was not confirmed [unconfirmed]; expect all three.

**Multi-paragraph speech.** A closing mark » is placed at the start of each new paragraph of a continuing quotation (Wikipedia).

**Ambiguities.** The Greek question mark is ; (U+003B or U+037E): a `;` before a tag is a question mark, not a semicolon. The Greek semicolon is · (U+00B7 / U+0387). The "double dash" –…– sets off parentheticals, with no spaces inside: «Ο Γιάννης θα έρθει –ελπίζω– σήμερα.»

**Examples**

- – Πότε θα πας διακοπές; (When are you going on holiday?)
- ― Μιλάει σοβαρά; ρώτησε την Μαρία. (Is he serious? he asked Maria.)
- «Ευτυχώς», μας είπε, «ήρθατε νωρίς». ("Fortunately," he told us, "you came early.")

**Sources**

- https://ebooks.edu.gr/ebooks/v/html/8547/2009/Grammatiki_E-ST-Dimotikou_html-apli/index_B4d.html (school grammar, 4.4 Σημεία στίξης)
- https://en.wikipedia.org/wiki/Quotation_mark (Greek section)
- https://el.wikipedia.org/wiki/Παύλα

### 3.10 Spanish (es)

**Conventions**

1. Raya — (U+2014) at paragraph start, attached to the first word with no space. Standard for dialogue in fiction in Spain and Latin America.
2. Comillas: « » (U+00AB, U+00BB) preferred by the RAE, then “ ” then ‘ ’ for nesting; Latin America commonly starts with “ ”. In fiction comillas mark thoughts, quotations and speech reproduced inside narration, not dialogue turns.

**Raya convention (RAE, Diccionario panhispánico de dudas, "raya")**

- The opening raya is attached to the speech: `—Speech`.
- The raya that opens the narrator's comment is preceded by a space and attached to the comment: `speech —comment`.
- If the character does not continue, there is no closing raya.
- If the character continues, a closing raya is attached to the end of the comment, and the punctuation of the interrupted speech (period, comma, semicolon, colon) follows that closing raya: `—Speech —comment—. More speech.`
- Comment with a verb of speech starts in lower case even after ? or !. Comment without a verb of speech: the speech ends with a period and the comment starts with a capital: `—Speech. —Comment—. More speech.`

**Telling the dashes apart.** Spacing decides: `space + — + letter` opens a tag; `letter + — + (punctuation or space)` closes it. A raya pair used for a parenthetical inside narration or speech has the same shape (`—aside—`), so inside a dialogue paragraph a parenthetical and a tag are distinguishable only by content.

**Comillas.** A narrator's comment inside a quoted text is set off with rayas without closing the comillas. For a quotation that runs over several paragraphs, each paragraph after the first starts with a closing mark » (comillas de seguir). (RAE "comillas" page could not be fetched; see section 5.)

**Ambiguities.** Inverted ¿ ¡ open questions and exclamations inside speech. Plain-text sources replace — with - or --, usually keeping the attached spacing.

**Examples**

- —Espero que todo salga bien —dijo Azucena con gesto ilusionado. (I hope everything goes well —said Azucena with a hopeful look.)
- —Lo principal es sentirse viva —añadió Pilar—. Afortunada o desafortunada, pero viva. (The main thing is to feel alive —added Pilar—. Lucky or unlucky, but alive.)
- —¡Esto que has hecho —gritó— es una auténtica locura! (What you have done —he shouted— is sheer madness!)
- —Me voy ya. —Se puso en pie con gesto decidido—. No hace falta que me acompañe. (I'm going now. —He stood up resolutely—. No need to see me out.)
- «No tengo nada que perder», pensó Manuela. (thought in comillas; from memory of the DPD, see section 5)

**Sources**

- https://www.rae.es/dpd/raya
- https://www.rae.es/dpd/comillas (HTTP 403 to the fetch tool)
- https://es.wikipedia.org/wiki/Raya_(puntuación)
- https://en.wikipedia.org/wiki/Quotation_mark (Spanish section)

### 3.11 Estonian (et)

**Conventions**

1. „ “ (U+201E, U+201C); nested « ». The orthography rules (Eesti keele õigekirja põhireeglid, rule 51) put direct speech in quotation marks.
2. Dash-introduced dialogue (mõttekriips) in fiction [unconfirmed].
3. Straight " " in plain text; „ ” (closing U+201D) occurs because of keyboard and font substitutions.

**Tag placement.** Tag before speech: colon. Tag after or inside: each stretch of speech has its own pair; ? and ! stay inside. The position of the comma that replaces the period (inside or outside the closing mark) could not be confirmed: the EKI summary obtained was ambiguous [unconfirmed]. Accept both `„…,“ ütles` and `„…“, ütles`.

**Examples** (all †)

- „Ma tulen homme.“ (I'll come tomorrow.)
- „Ma tulen homme,“ ütles Mari. (… said Mari.)
- „Ma tulen homme,“ ütles Mari, „kui vihma ei saja.“ (… "if it doesn't rain.")

**Sources**

- https://eki.ee/wp-content/uploads/2025/08/Eesti-keele-oigekirja-pohireeglid.pdf (rule 51; via search summary)
- https://keeleabi.eki.ee/pdf/ks5_221.pdf ("Kuidas vormistada otsekõnet?"; PDF text could not be extracted)
- https://en.wikipedia.org/wiki/Quotation_mark (summary table)

### 3.12 Finnish (fi)

**Conventions**

1. Lainausmerkit ” ” (U+201D on both sides); inner ’ ’ (U+2019 on both sides, the same character as the apostrophe). Straight " is the accepted fallback.
2. » » (U+00BB on both sides) in some books and newspapers.
3. Vuorosanaviiva (repliikkiviiva): en dash – (U+2013) + space at the start of the line; common in fiction and interviews. No closing mark.

**Quote convention.** Tag after: ”Speech”, tag. (comma after the closing mark; no comma after ? or !). Inserted tag in one sentence: ”Speech”, tag, ”speech.” Tag first: colon.

**Dash convention (Kielitoimiston ohjepankki)**

- Each turn starts on a new line with – and a space. Narration after a line of speech starts on a new line.
- Tag after: comma then tag, no dash: `– Speech, tag.` After ? or ! the tag follows directly.
- Speech resumed on the same line after the tag takes a new dash: `– Speech, tag. – Speech.` or, inside one sentence, `– Speech, tag, – speech.`

**Telling the dashes apart.** A mid-line `– ` after the tag's period or comma resumes speech. The tag itself is opened by a comma (or ? / !), not by a dash, so the start of the tag must be found from `, ` / `? ` / `! ` followed by a lower-case clause containing a speech verb.

**Ambiguities.** Opening and closing marks are identical (” ” and » »), so pairing is by alternation only.

**Examples**

- – Joo, viiden minuutin kuluttua. (Yes, in five minutes.)
- – Aika kuluu kuin lentäen, totesi Suvi. (Time flies, Suvi remarked.)
- – Iina rakas, huokaisi Janne, – tästä ei taida tulla mitään. (Iina dear, sighed Janne, – I don't think this will come to anything.)
- – Frakki, älähti Huikari. – Missä on frakki? (The tailcoat, yelped Huikari. – Where is the tailcoat?)
- ”Ei häviöstä kannata masentua”, valmentaja lohdutti, ”harjoitellaan vain entistä ahkerammin.” ("No point being downcast about losing," the coach consoled, "we'll just train harder.")

**Sources**

- https://kielitoimistonohjepankki.fi/ohje/lainausmerkit-ja-vuorosanaviiva
- https://kielitoimistonohjepankki.fi/ohje/lainausmerkit-ja-suora-lainaus
- https://kielikello.fi/lainausmerkit

### 3.13 French (fr)

**Conventions**

1. Dash only: tiret cadratin — (U+2014) + space at the start of each reply, no guillemets. Increasingly the norm in current publishing. The demi-cadratin – (U+2013) is widely used in its place.
2. Guillemets around the whole exchange: « opens before the first reply, each change of speaker inside starts on a new line with —, and » closes after the last reply. The first reply has no dash.
3. « » for a single line of speech inside narration. “ ” as a second level or in English-influenced texts; ‹ › as second level (notably Swiss).

**Spacing.** A space inside the guillemets: no-break space U+00A0 or narrow no-break space U+202F (Swiss typography: narrow or none). Plain text often has an ordinary space or none. A space also precedes ? ! ; : in French, usually U+202F or U+00A0.

**Tag (incise).** The incise stays inside the guillemets without closing them and is set off only by commas (or follows ? ! … directly). The guillemets are closed before an incise only when it follows the last reply. The incise has inverted verb–subject order (dit-il, répondit Lucie) and starts in lower case. With the dash-only convention nothing but a comma separates speech from incise, and nothing marks where speech resumes.

**Telling things apart.** No mechanical rule exists. Heuristic: an incise begins after `,` `?` `!` `…` with a lower-case inverted speech verb and ends at the next comma or sentence end. Narration that interrupts an exchange in a new paragraph closes the guillemets (convention 2) or simply has no dash (convention 1).

**Multi-paragraph speech.** When one reply has several paragraphs, each additional paragraph is introduced by an opening guillemet « (guillemet de suite); publishers increasingly omit it. Older books use » instead.

**Examples**

- — Si on allait manger ! (Shall we go and eat!)
- — Je viens, dit-elle. (I'm coming, she said.)
- « Viens quand tu veux, dit-il en se levant. Je serai chez moi. » ("Come when you like," he said, getting up. "I'll be at home." — one pair, incise inside)
- — Viens quand tu veux, dit-il en se levant. Je serai chez moi. † (same, dash-only)
- « Si on allait danser ! / — Bonne idée. J’ai besoin de me dégourdir les jambes. / — Pierre, de toute façon, tu as toujours besoin de bouger ! » (whole exchange inside one pair; "/" marks a line break)

**Sources**

- https://fr.wikipedia.org/wiki/Guillemet (section "Dialogues")
- https://www.aproposdecriture.com/regles-typographiques-du-dialogue
- https://www.plumenoires.com/blogs/guides-decriture-conseils-astuces-et-ressources/comment-ecrire-un-dialogue-ponctuation
- https://www.projet-voltaire.fr/ressources/signes-de-ponctuation-francais

### 3.14 Hindi (hi)

**Conventions**

1. Double quotation marks (उद्धरण चिह्न): " " (U+0022) or “ ” (U+201C, U+201D); inner ' ' or ‘ ’.
2. A dash after the speaker's name or after the tag verb, then the speech with or without quotes (रमेश – …; older fiction: बोला— …). The name-plus-dash form is attested for script-style dialogue; its use in novels was not confirmed [unconfirmed].

**Tag placement.** Tag first: comma (sometimes a dash or colon), then the quote: उसने कहा, "…"। Tag after: closing quote then tag. The sentence-final mark is the danda । (U+0964); ? and ! are as in English. The danda appears both inside and outside the closing mark depending on the publisher.

**Ambiguities.** Quotes also mark titles and emphasised words. Devanagari text mixes straight and curly quotes freely.

**Examples**

- उसने कहा, "मुझे भूख लगी है"। (He said, "I am hungry".)
- "मैं कल आऊँगा," उसने कहा। † ("I'll come tomorrow," he said.)
- "मैं कल आऊँगा," उसने कहा, "अगर बारिश नहीं हुई।" † (… "if it doesn't rain.")

**Sources**

- https://www.lingq.com/en/grammar-resource/hindi/punctuation-marks
- https://blogs.transparent.com/hindi/punctuation-in-hindi/
- https://en.wikipedia.org/wiki/Quotation_mark (summary table)

### 3.15 Croatian (hr)

**Conventions.** Hrvatski pravopis 8.16.1: direct speech is introduced by quotation marks or by dashes; in print both are used.

1. „ ” (U+201E, U+201D); » « also used (U+00BB opening); inner ‘ ’.
2. Dash – (U+2013), spaced.

**Quote convention.** „Speech”, tag. (comma outside). ? and ! inside, no comma. Inserted tag: „Speech”, tag, „speech.” If the speech itself needs a comma at the break, it stays inside: „Dobro sam, majko,” rekao je Marko, „iako to nitko ne vidi.”

**Dash convention (the official examples)**

- Tag after: `– Speech. – tag.` The speech keeps its own final mark (period, ?, !) before the dash.
- Tag inserted within a sentence: `– Speech – tag – speech.` A comma belonging to the speech stays before the first dash.
- After a narration lead-in with a colon the dash follows on the same line: `Marko je rekao: – Dobro sam.` Speech followed by more narration is closed with a dash: `Marko je uskliknuo: – Dobro sam! – i nastavio: – Žao mi je.`

**Telling the dashes apart.** Dashes alternate within the paragraph: speech-open, tag-open, speech-resume. A `: –` sequence always opens speech.

**Ambiguities.** ” U+201D is the closing mark of „ ” (German closes with “ U+201C).

**Examples**

- – Dobro sam. – rekao je Marko. (I'm fine. – said Marko.)
- – Dobro sam – rekao je Marko – jer sve ide po planu. (I'm fine – said Marko – because everything is going to plan.)
- „Dobro sam”, rekao je Marko, „jer sve ide po planu.”
- Marko je upitao: – Jesi li dobro? – i nastavio: – Žao mi je. (Marko asked: – Are you all right? – and went on: – I'm sorry.)

**Sources**

- https://pravopis.hr/pravilo/pravopisni-znakovi-u-upravnome-govoru/72
- https://en.wikipedia.org/wiki/Quotation_mark (summary table; notes 35–36)

### 3.16 Hungarian (hu)

**Conventions**

1. Dash (gondolatjel) – (U+2013), spaced, at paragraph start. The Academy rules (AkH 12, § 259) state that fiction uses dashes instead of quotation marks.
2. „ ” (U+201E, U+201D) for quotations; second level » « (U+00BB opening); third level ’ ’.

**Dash convention (AkH § 259)**

- Tag before: narration ends in a colon; the speech starts on a new line with a dash; no dash after it.
- Tag after: `– Speech? – tag.` A final period of the speech is dropped; ? and ! are kept.
- Tag interrupting: `– Speech – tag. – Speech.` Within a single sentence: `– Speech – tag –, speech.` [the comma position in the one-sentence case is unconfirmed].

**Quote convention (AkH § 257).** The tag is joined with dashes, not commas: „Speech” – tag. Inserted tag stays inside one pair: „Speech – tag – speech.”

**Telling the dashes apart.** As in Polish and Bulgarian: the first mid-line dash opens the tag; a dash after the tag's period resumes speech. The same spaced en dash is the ordinary Hungarian parenthetical dash.

**Examples**

- – Nem is tudom. (I don't really know.)
- – Ugye, hiszel nekem? – kérdezte reménykedve. (You do believe me, don't you? – he asked hopefully.)
- – Nagyon vártalak már – fogadta a barátját. – Sok a teendőnk. (I've been waiting for you – he greeted his friend. – We have a lot to do.)
- „A tudományos felfogás szerint – írja Kosztolányi – nincs semmiféle rangkülönbség a nyelvek között.” (quotation with inserted tag inside one pair)

**Sources**

- https://helyesiras.mta.hu/helyesiras/default/akh12 (§§ 257–259)
- https://en.wikipedia.org/wiki/Quotation_mark (Hungarian section)

### 3.17 Indonesian (id)

**Conventions**

1. Double quotes “ ” (U+201C, U+201D) or straight " ". The official orthography (EYD V) prints straight quotes.
2. Single ‘ ’ / ' ' for a quotation inside a quotation.

**Tag placement (EYD V).** As in US English: the comma is inside the closing mark: "…," kata X. No comma after ? or !. Tag first: comma, then the quote. Inserted tag: "…," tag, "…."

**Ambiguities.** Quotes also mark titles of poems, songs and articles, and terms with a special meaning ("amplop"). The apostrophe ' occurs in transliterated words (Qur'an, Jum'at).

**Examples**

- "Merdeka atau mati!" seru Bung Tomo dalam pidatonya. ("Freedom or death!" cried Bung Tomo in his speech.)
- Kata nenek saya, "Kita harus berbagi dalam hidup ini." (My grandmother said, "We must share in this life.")
- "Kita harus berbagi dalam hidup ini," kata nenek saya, "karena manusia adalah makhluk sosial." (… "because humans are social beings.")

**Sources**

- https://ejaan.kemendikdasmen.go.id/eyd/penggunaan-tanda-baca/tanda-petik
- https://ejaan.kemendikdasmen.go.id/eyd/penggunaan-tanda-baca/tanda-koma
- https://www.ruangguru.com/blog/kalimat-langsung-dan-kalimat-tidak-langsung

### 3.18 Italian (it)

**Conventions.** Three systems coexist; each publisher picks one.

1. Caporali « » (U+00AB, U+00BB), no inner spaces. The most common choice of Italian publishers; “ ” then serves as the inner level.
2. Virgolette alte “ ” (U+201C, U+201D), frequent in translations from English; straight " in typed text.
3. Lineetta / trattino lungo: – (U+2013) or — (U+2014), spaced.

**Quote conventions 1 and 2.** The quote is closed before the tag and reopened after it. Punctuation varies by house: `«Le sei» le risposi, «credo.»`, `«Penso proprio», disse, «che mi farò un caffè.»`, `“Facciamo una passeggiata,” rispose Maria.` A parser must accept the comma inside, outside or absent, and the final period inside or outside.

**Dash convention**

- When the paragraph consists only of speech, or ends with the speech, the dash appears only at the start.
- When anything follows the speech in the same paragraph, a closing dash is added: `– Che ore sono? – mi chiese.`
- If the sentence continues after the speech, a comma precedes the closing dash unless ? ! … precede it: `Le risposi: – Le sei, – e guardai da un’altra parte.` The same comma + dash introduces the second part of a line split by a tag. Other houses omit the comma: `— Non ci credo — disse lei, e si voltò.`
- Speech can start mid-paragraph after a colon: `Mi chiese: – Che ore sono?`

**Telling the dashes apart.** Dashes alternate within the paragraph; `: –` always opens speech.

**Ambiguities.** A hyphen-minus is often typed for the dash. “ ” inside « » can be an inner quotation, a title or an emphasised term.

**Examples**

- «Che ore sono?» mi chiese. ("What time is it?" she asked me.)
- «Le sei» le risposi, «credo.» ("Six," I answered, "I think.")
- – Che ore sono? (speech only, dash)
- Mi chiese: – Che ore sono? – indicandosi il polso. (She asked me: – What time is it? – pointing at her wrist.)
- — Non ci credo — disse lei, e si voltò. (I don't believe it — she said, and turned away.)

**Sources**

- https://moodle2.units.it/pluginfile.php/382287/mod_resource/content/1/discorso_diretto.pdf (University of Trieste hand-out)
- https://www.typetak.com/it/blog/novel_punctuation
- https://chaptershift.com/articles/it/caporali-virgolette-o-trattino-come-punteggiare-i-dialoghi
- https://www.scritturacreativa.org/la-punteggiatura-nei-dialoghi-guida-al-discorso-diretto

### 3.19 Lithuanian (lt)

**Conventions.** VLKK punctuation rules: direct speech is set off by dashes or by quotation marks.

1. Dash – (U+2013), spaced, at the start of each turn. Used for dialogue.
2. „ “ (U+201E, U+201C), inner ‚ ‘, for speech inside a narrative line and for quotations.

**Dash convention.** Russian-type: punctuation and dash on both sides of the tag.

- Tag after: comma (or ? ! …), dash, tag in lower case: `– Eime, – pasakė sesuo.`
- Tag inside one sentence: `– Speech, – tag, – speech.`
- Tag between two sentences: `– Speech, – tag. – Speech.`

**Quote convention.** `„Speech“, – tag.` and `„Speech?“ – tag.` (comma after the closing mark, then a dash). Tag first: colon.

**Telling the dashes apart.** The tag-opening dash is preceded by `,` `?` `!` `…`. The speech-resuming dash is preceded by the tag's `.` or `,`.

**Examples**

- – Ar paruošei pamokas? (Have you done your homework?)
- – Kur? – nustebo brolis. (Where? – the brother was surprised.)
- – Beveik, – atsakė Tomas. – Liko tik matematika. (Almost, – answered Tomas. – Only maths is left.)
- – Rytoj, – tarė treneris, – treniruotė vyks anksčiau. (Tomorrow, – said the coach, – training will be earlier.)
- „Rašykite tvarkingai“, – priminė mokytoja. ("Write neatly," – the teacher reminded.)

**Sources**

- https://www.vlkk.lt/vlkk-nutarimai/nutarimai/nutarimas-del-privalomosios-skyrybos-taisykliu (HTTP 403 to the fetch tool; one sentence seen in a search snippet)
- https://mokslai.lietuviuzodynas.lt/lietuviu-kalba/skyrybos-taisykles
- https://www.vle.lt/straipsnis/tiesiogine-kalba/

### 3.20 Latvian (lv)

**Conventions**

1. Quotes (pēdiņas): „ ” (U+201E, U+201D), “ ” or straight " ". Nested « ».
2. Dash (domuzīme) — (U+2014) or – (U+2013), spaced, usually with each turn on a new line. A school source states that printed text usually uses dashes in place of quotes.

**Quote convention.** The closing mark goes after the final punctuation. The comma that replaces the period is inside: `"Speech," tag.` Inserted tag: `"Speech," tag, "speech."` Two sentences: `"Speech?" tag. "Speech."`

**Dash convention**

- Tag first: `Tag: — Speech.`
- Tag after: `— Speech! — tag.`; with a declarative sentence `— Speech, — tag.`
- Tag inside: `— Speech, — tag, — speech.`
- The dash is placed only at the start of the speech; a dash after it is used only when narration follows.

**Examples**

- Jānis teica savai draudzenei: — Tu šodien labi izskaties! (Jānis said to his girlfriend: — You look good today!)
- — Tu šodien labi izskaties! — Jānis teica savai draudzenei.
- — Ja šodien nelīs, — sprieda Jānis, — dosimies uz ezeru. (If it doesn't rain today, — reasoned Jānis, — we'll go to the lake.)
- "Parādīsi ceļu uz staciju?" Jānis vaicāja ceļabiedram. "Jādodas tomēr būtu ceļā." ("Will you show me the way to the station?" Jānis asked his companion. "We ought to get going.")

**Sources**

- https://lv.wikipedia.org/wiki/Tiešā_runa
- https://www.uzdevumi.lv/p/latviesu-valoda/5-klase/teikums-sazina-7452/re-7dee0a1b-435c-453d-bf88-2e9f31ae408b
- https://en.wikipedia.org/wiki/Quotation_mark (summary table)

### 3.21 Dutch (nl)

**Conventions**

1. Single quotes ‘ ’ (U+2018, U+2019), inner “ ”. A University of Trieste translation hand-out states that Dutch uses the single high quote almost exclusively for direct speech; this is the normal style of current Dutch novels.
2. Double “ ” (U+201C, U+201D), inner ‘ ’ (listed as standard in Wikipedia's table; common in newspapers).
3. Traditional „ ” (U+201E, U+201D), inner ‚ ’; taught in handwriting, still used by some newspapers.
4. Straight ' and " in plain text. « » occasionally in Belgium.

**Tag placement.** The quote is closed before the tag and reopened after it. Dutch Wikipedia's example puts the comma outside: „Hallo”, zei Jan, „waar ga je naartoe?” Modern fiction commonly puts it inside: ‘Hallo,’ zei Jan [inside placement unconfirmed from a fetched source]. Accept both.

**Multi-paragraph speech.** Each paragraph opens with an opening mark.

**Ambiguities.** With ‘ ’ as the main pair the apostrophe problem is severe: ’s ochtends, ’t, zo’n, auto’s, Hans’ all contain U+2019, and software often turns the leading apostrophe of ’s and ’t into ‘ U+2018. A dash (gedachtestreepje) before speech is mentioned by a literary lexicon as a possible way to mark direct speech; rare.

**Examples**

- „Hallo”, zei Jan, „waar ga je naartoe?” ("Hello," said Jan, "where are you going?")
- ‘Ik kom morgen.’ † (I'll come tomorrow.)
- ‘Ik kom morgen,’ zei hij. † (… he said.)
- ‘Ik kom morgen,’ zei hij, ‘als het niet regent.’ † (… 'if it doesn't rain.')

**Sources**

- https://nl.wikipedia.org/wiki/Aanhalingsteken
- https://moodle2.units.it/pluginfile.php/382287/mod_resource/content/1/discorso_diretto.pdf (statement on Dutch practice)
- https://en.wikipedia.org/wiki/Quotation_mark (Dutch section; note 40 cites Onze Taal)

### 3.22 Polish (pl)

**Conventions**

1. Dash at paragraph start, spaced: półpauza – (U+2013) or pauza — (U+2014). Almost universal in fiction. PWN: the dash alone separates speech from the narrator; quotes and commas are not used for dialogue.
2. „ ” (U+201E, U+201D) for quotations and thoughts; nested » « (U+00BB opening) or « »; ‚ ’ in the 1983 standard.

**Dash convention**

- Tag with a verb of speech: no period at the end of the speech (other marks are kept), dash, tag in lower case, verb before subject: `– Speech – powiedział X.`
- Narrator sentence without a verb of speech: the speech ends with a period or other mark, dash, sentence with a capital: `– Speech. – Henry złapał …`
- Speech resumed: the tag ends with a period (or comma), then a dash: `– Speech – tag. – Speech.`
- Quotation followed by a tag: `„Speech” – tag.` (dash, not comma).

**Telling the dashes apart.** Dashes alternate within the paragraph. Style guides advise against dash parentheticals inside dialogue because they are indistinguishable from tags; authors still write them.

**Examples**

- – Wiem – odrzekła. (I know – she replied.)
- – Co za chała! – powiedział chłopiec. (What rubbish! – said the boy.)
- – Cicho bądź, bo nas znajdzie. – Henry złapał przyjaciela za ramię. (Be quiet or he'll find us. – Henry grabbed his friend by the arm.)
- — Jak się nazywa ta wieś, panie? — zapytał przybysz. (What is this village called, sir? — asked the stranger.)
- – Wiem – odrzekła. – Ale to niczego nie zmienia. † (I know – she replied. – But it changes nothing.)

**Sources**

- https://sjp.pwn.pl/poradnia/haslo/interpunkcja-w-dialogu;24933.html
- https://straznikslow.co.uk/jak-zapisac-dialogi-postawy-pisania
- https://en.wikipedia.org/wiki/Quotation_mark (Polish section)

### 3.23 Portuguese (pt)

**Conventions**

1. Travessão — (U+2014), spaced, at paragraph start. Dominant for dialogue in fiction in both Portugal and Brazil. The meia-risca – (U+2013) and hyphen are common substitutes.
2. Aspas: pt-PT « » (U+00AB, U+00BB) then “ ” then ‘ ’; pt-BR “ ” then ‘ ’. In fiction used for thoughts, quotations, a single line of speech inside narration, and in translations that keep the English system.

**Travessão convention**

- Tag after: `— Speech — tag.` The tag is in lower case when it has a speech verb.
- Speech resumed: `— Speech — tag. — Speech.` Same speaker, same line.
- Tag inside one sentence: a comma belonging to the speech is placed after the second travessão: `— Speech — tag —, speech.` (Brazilian editorial guidance).
- Narration without a speech verb after the speech: the speech keeps its final mark and the narration starts with a capital.
- Quotes with a dash before the tag also occur: `«Amanhã vai chover» — disse o Manuel.`

**Telling the dashes apart.** Dashes alternate within the paragraph. The same spaced travessão pair marks parentheticals in narration (`Ela sorriu — um sorriso tímido — e continuou`), so alternation is unreliable when the speech itself contains a dash aside.

**Examples**

- — Mãe! Mãe! Cadê você? (Mum! Mum! Where are you?)
- — Você poderia me passar o sal? — pediu João, sem desviar o olhar do prato. (Could you pass me the salt? — asked João, not looking up from his plate.)
- — Amanhã vai chover — disse o Manuel. — O céu está muito escuro. (It will rain tomorrow — said Manuel. — The sky is very dark.)
- «Amanhã vai chover» — disse o Manuel. (pt-PT quotes + dash)

**Sources**

- https://ciberduvidas.iscte-iul.pt/consultorio/perguntas/a-pontuacao-no-discurso-direto-2/35229
- https://ciberduvidas.iscte-iul.pt/consultorio/perguntas/pontuacao-no-discurso-directo/25088
- https://brasilescola.uol.com.br/gramatica/travessao.htm
- https://novelbrasil.com/o-guia-quase-definitivo-de-como-pontuar-corretamente-falas-e-pensamentos (via search excerpt)
- https://en.wikipedia.org/wiki/Quotation_mark (Portuguese section)

### 3.24 Romanian (ro)

**Conventions**

1. Linia de dialog at the start of a new paragraph, followed by a space: — (U+2014), ― (U+2015) or – (U+2013). DOOM prints –. Dominant in fiction.
2. Ghilimele „ ” (U+201E, U+201D), nested « ». Used "in competition with" the dialogue dash as a mark of direct speech; a colon may precede either.

**Tag placement.** The norm and its literary examples show the tag following the speech directly with a comma, or with no mark after ? or !, in lower case: «A adormit! zice cucoana.» (Caragiale, cited in DOOM). No fetched source gave a rule for a second dash before the tag or for how speech resumes after it [unconfirmed]. Current books show both comma-delimited tags (`— Speech, zise el.`) and dash-delimited tags (`— Speech — zise el.`); accept both.

**Ambiguities.** Legacy texts use cedilla-era encodings and straight quotes; „ ” is often typed as ,, ''. Speech verbs follow ? and ! in lower case, which helps locate a comma-less tag.

**Examples**

- – Mam-mare, de ce nu mai vine? (Granny, why isn't he coming?)
- Dl. Goe … zice încruntat: / – Mam-mare, de ce nu mai vine? (Master Goe … says frowning: / – Granny, why isn't he coming?)
- A adormit! zice cucoana. (He's fallen asleep! says the lady. — tag with no delimiter after "!")
- — Vino aici, zise el. † (Come here, he said.)

**Sources**

- https://doom.lingv.ro/studiu_introductiv_complet (DOOM 3, capitalisation rules with dialogue examples)
- https://dexonline.ro/article/Punctuația
- https://ro.wikipedia.org/wiki/Linie_de_dialog

### 3.25 Russian (ru)

**Conventions**

1. Dialogue: each turn on a new line starting with — (U+2014) + space; no quotes, even when the turn contains a tag.
2. Direct speech inside a paragraph: « » (U+00AB, U+00BB), nested „ “ (U+201E, U+201C). No inner spaces.
3. Short exchange in one line: each reply in « », replies separated by dashes.

**Dash convention**

- Tag after: speech ends with `,` (replacing the period) or `?` `!` `…`, then space, dash, space, tag in lower case: `— П, — а.` / `— П? — а.`
- Tag inside one sentence: `— П, — а, — п.` (continuation in lower case).
- Tag between two sentences: `— П, — а. — П.` / `— П! — а. — П.`
- Tag with a second speech verb introducing the continuation: colon + dash: `— П, — а и а: — П.`

**Quote convention.** Tag first: `А: «П».` Tag after: `«П», — а.` / `«П?» — а.` Tag inside: one pair around the whole speech, the tag set off with comma + dash inside it: `«П, — а. — П».`

**Telling the dashes apart.** The tag-opening dash is preceded by `,` `!` `?` `…` (and by the closing » in the quote convention). The speech-resuming dash is preceded by the tag's `.` `,` or `:`. An ordinary Russian dash inside speech (copula dash, «Москва — столица») is normally preceded by a word, not by a comma; but comma + dash is also legitimate ordinary punctuation, so the rule is a strong heuristic, not a guarantee.

**Ambiguities.** Plain-text libraries type - or -- for the dash and " for « ». „ “ for nesting closes with U+201C.

**Examples**

- — Кто там? (Who's there?)
- «Буду поздно, — сказал Сидоров. — Ложись спокойно спать». ("I'll be late, — said Sidorov. — Go to bed and don't worry.")
- — Идём, холодно, — сказал Макаров и угрюмо спросил: — Что молчишь? (Let's go, it's cold, — said Makarov and asked gloomily: — Why so quiet?)
- «Кто там?» — спросил дядя Фёдор. — «Это я!» (one-line exchange in quotes)

**Sources**

- https://ru.wikipedia.org/wiki/Прямая_речь
- https://en.wikipedia.org/wiki/Quotation_mark (Russian, Ukrainian, Belarusian section)

### 3.26 Slovak (sk)

**Conventions**

1. „ “ (U+201E, U+201C), inner ‚ ‘ (Pravidlá slovenského pravopisu 2000, pp. 107–108).
2. Dashes in place of the quotation marks at the start and end of direct speech (stated in a TASR language column; details of the tag rules not found [unconfirmed]).
3. » « as an alternative pair.

**Tag placement.** As in Czech: `„Speech,“ tag, „speech.“` with the comma inside the closing mark; ? and ! inside.

**Examples**

- „Nezabudni si napísať úlohu,“ povedala som, „určite sa bude kontrolovať.“ ("Don't forget to do your homework," I said, "it will certainly be checked.")
- „Môj otec mi často hovoril: ‚Neboj sa!‘“ (nested: "My father often told me: 'Don't be afraid!'")
- – Neboj sa, – povedal otec. † (dash variant, constructed; delimiters unconfirmed)

**Sources**

- https://www.teraz.sk/slovencina/slovencina-ako-pouzivat-slovenske/348361-clanok.html
- https://www.juls.savba.sk/ediela/psp2000/psp.pdf (official rules; cited, not read in full)
- https://en.wikipedia.org/wiki/Quotation_mark (summary table)

### 3.27 Slovene (sl)

**Conventions**

1. » « (U+00BB opening, U+00AB closing), no inner spaces. Used in all the Slovene sources consulted.
2. „ “ (U+201E, U+201C), inner ‚ ‘ (listed as standard in Wikipedia's table).
3. Dash-introduced speech (pomišljaj) [unconfirmed].

**Tag placement.** The comma that replaces the period goes inside the closing mark: `»Speech,« tag.` ? and ! inside, no comma. Tag first: colon. Inserted tag: `»Speech,« tag, »speech?«`

**Ambiguities.** Same characters as French guillemets in the opposite roles.

**Examples**

- Mama je rekla: »Pridi in pojej.« (Mother said: "Come and eat.")
- »Dež bo,« je rekla. ("It's going to rain," she said.)
- »In kod,« je vprašala mama, »si hodil cel večer?« ("And where," asked Mother, "have you been all evening?")

**Sources**

- https://www.leemeta.si/blog/slovnica/locila-pri-citiranju-premem-govoru
- https://sl.wikipedia.org/wiki/Premi_govor
- https://en.wikipedia.org/wiki/Quotation_mark (summary table)

### 3.28 Swedish (sv)

**Conventions**

1. Talstreck (pratminus, replikstreck, anföringsstreck): en dash – (U+2013) + space (ordinary or no-break) at the start of an indented paragraph. No closing mark. The long — is not normally used in Swedish.
2. Citattecken ” ” (U+201D on both sides); inner ’ ’ (U+2019 on both sides).
3. » » (U+00BB on both sides) or » «; rare.

**Dash convention**

- Tag after: the tag follows the speech in lower case even after . ! ?; a comma may mark the end of the speech: `– Det blir fint väder i dag, sa Lisa.` / `– Aj! skrek Lisa …`
- Speech resumed after the tag on the same line: either with no mark at all (`– Kom! Skynda er! ropade han. Ni kan inte ana vad jag har hittat!`) or with a new dash (`… ropade han. – Ni kan inte ana vad jag har hittat!`).
- Tag first: colon, then the speech on a new line with a dash.

**Quote convention.** `”Speech”, tag.` (comma after the closing mark). Narration after speech without a speech verb: `”Speech.” Hon flackade med blicken.`

**Telling things apart.** The tag is not opened by a dash. When speech resumes without a dash, nothing marks the boundary: in `– Aj! skrek Lisa och vände på huvudet. Det gjorde ont.` the last sentence is narration, while in the "Ni kan inte ana" example the last sentence is speech. This cannot be decided from punctuation.

**Ambiguities.** Identical opening and closing marks.

**Examples**

- – I dag har jag varit hos frisören och urmakaren. (Today I've been to the hairdresser and the watchmaker.)
- – Det blir fint väder i dag, sa Lisa. (It'll be fine weather today, said Lisa.)
- – Kom! Skynda er, ropade han. – Ni kan inte ana vad jag har hittat! (Come! Hurry, he shouted. – You can't imagine what I've found!)
- ”Jag går till skolan nu”, sa han. ("I'm going to school now," he said.)

**Sources**

- https://sv.wikipedia.org/wiki/Tankstreck
- https://annagable.com/2015/09/03/skriva-dialog
- https://helenaaskrivcoach.com/2022/04/24/dialog-och-anforingsverb-skriv-repliker
- https://en.wikipedia.org/wiki/Quotation_mark (Finnish and Swedish section)

### 3.29 Turkish (tr)

**Conventions**

1. Konuşma çizgisi (uzun çizgi): — (U+2014) at the start of the line; TDK's own examples also print – (U+2013). With or without a following space (TDK examples have a space; other sources print `—Isındın mı biraz?`). No closing mark.
2. Tırnak işareti “ ” (U+201C, U+201D), inner ‘ ’. TDK: when speech is given in quotation marks the dash is not used.
3. « » rare.

**Tag placement.** Dash convention: the tag follows after a comma, with no second dash: `– Speech, diye sordu.` / `— Speech, dedi.` The narration before the speech ends with a comma or a colon and the speech starts on the next line. Quote convention: the sentence-final mark of the speech is inside the quotes and the tag follows directly: `Adam “Bir gün beni anlayacaksın.” dedi.` No source showed speech resumed after a tag in the dash convention [unconfirmed].

**Ambiguities.** The apostrophe (kesme işareti) ’ / ' is very frequent after proper names (Ahmet’in, Antalya’ya), so single quotes cannot be paired naively. Titles and emphasised words take “ ”.

**Examples**

- — Eski şehri gezdin mi? (Did you tour the old town?)
- – Bu akşam Datça’ya gidiyor musunuz, diye sordu. (Are you going to Datça this evening, he asked.)
- Bahçe kapısını açtı. Sermet Bey’e, / – Bu anahtar köşkü de açar, dedi. (He opened the garden gate. To Sermet Bey, / – This key opens the villa too, he said.)
- Adam “Bir gün beni anlayacaksın.” dedi. (The man said, "One day you will understand me.")

**Sources**

- https://journo.com.tr/noktalama-isaretleri-tdk (reproduces the TDK rules)
- https://www.turkdilbilgisi.com/noktalama-isaretleri-tdk-kurallari
- https://en.wikipedia.org/wiki/Quotation_mark (summary table; "Quotation dash")

### 3.30 Ukrainian (uk)

**Conventions.** Український правопис 2019, § 167: direct speech is marked with quotes or with a dash.

1. Speech that starts a paragraph: — (U+2014) + space, no quotes. Standard for dialogue.
2. Speech inside a line: « » (U+00AB, U+00BB); nested “ ” or „ “ (§ 164 also lists „ ”).
3. One-line exchange: «П?» — «П». — «П!»

**Tag rules.** Identical in mechanics to Russian.

- `— П, — а.` / `— П! — а.` / `— П? — а.`
- `«П», — а.` / `«П?» — а.`
- Inside one pair: `«П, — а, — п».` / `«П, — а. — П».` / `«П? — а. — П».` / `«П, — а: — П».`
- Tag first: colon. The final period goes after the closing ».

**Telling the dashes apart.** As Russian (3.25).

**Ambiguities.** The Ukrainian apostrophe (’ U+2019, ʼ U+02BC or ' U+0027) occurs inside words (м’яч, п’ять, Голуб’ята) and is never a quote. The orthography itself prints the dash as – in headings and — in examples.

**Examples**

- — Ти звідки? (Where are you from?)
- — З дому. З Підлісного, — відповіла Яринка. (From home. From Pidlisne, — answered Yarynka.)
- — Тату! татку! — упізнали діти. (Dad! Daddy! — the children recognised him.)
- «Я втомився, — зітхнув Петро. — Відпочинемо». † ("I'm tired, — sighed Petro. — Let's rest.")
- «Невиправдані людські втрати — найбільша ганьба для командира», — говорив старший лейтенант. (quoted speech containing an ordinary dash, then comma + dash + tag)

**Sources**

- http://newpravopys.mova.info/pravopys.aspx?SectionID=4431 (Правопис 2019, § 167)
- https://pravopys.net/sections/125 (1993/2015 edition, § 125)
- https://zno.if.ua?p=4728 (scheme table based on the 2019 orthography)

### 3.31 Vietnamese (vi)

**Conventions**

1. Dấu gạch ngang at the start of the line for each turn: – (U+2013) or — (U+2014), typed as - (U+002D) in much plain text; always followed by a space. The lead-in narration ends in a colon and the speech starts on the next line. No closing mark.
2. Dấu ngoặc kép “ ” (U+201C, U+201D) or straight " ", after a colon and a space, usually on the same line. Used by many translated novels (the Vietnamese Harry Potter is cited as an example) and for quoted or reported lines.
3. « » rare; an optional no-break space inside.

**Tag placement.** Dash convention: a tag after the speech is set off by a second spaced dash: `– Speech! – A trả lời.` No source showed speech resumed after the tag [unconfirmed]; expect a third dash. Quote convention: tag first with a colon: `Ông ta nói với tôi: "…"`.

**Telling the dashes apart.** Vietnamese rules require a space on both sides of a punctuation dash and none around a hyphen, so a spaced dash inside a dash-opened paragraph is a tag boundary or a parenthetical, and an unspaced hyphen inside transliterated names (Lê-nin, Ma-ri Quy-ri) or dates (31-1-2020) is neither.

**Examples**

- – Cháu tên gì? (What is your name?)
- Bà hỏi: / – Cháu tên gì? (Grandmother asked: / – What is your name?)
- – Thưa bà, cháu tên A ạ! – A trả lời. (Ma'am, my name is A! – A answered.)
- Ông ta nói với tôi: "Đó là …" (He said to me: "That is …" — truncated in the source)

**Sources**

- https://vi.wikipedia.org/wiki/Dấu_gạch_ngang
- https://www.slideshare.net/slideshow/qui-tac-tieng-viet/16909202
- https://en.wikipedia.org/wiki/Quotation_mark (summary table; "Quotation dash")

## 4. Cross-language rules for a parser

### 4.1 Mechanical families

**Q. Paired-quote families.** Speech lies between an opening and a closing mark. The quote is closed before a tag and reopened after it, except Q7 and the Russian/Ukrainian/Hungarian inline form noted below.

| Family | Open … close | Languages (main or alternative use) |
|---|---|---|
| Q1 | “ … ” (U+201C … U+201D) | en-US, ko, id, hi, tr, vi, ar, pt-BR, it, es (Latin America), nl, lv; inner level in en-GB, es, pt-PT, el, uk, fr |
| Q2 | ‘ … ’ (U+2018 … U+2019) | en-GB, nl; thoughts in ko; inner level in Q1 languages |
| Q3 | „ … “ (U+201E … U+201C) | de, cs, sk, sl, bg, lt, et, da; inner level in ru, uk |
| Q4 | „ … ” (U+201E … U+201D) | pl, hu, ro, hr, lv, nl (traditional) |
| Q5 | « … » (U+00AB … U+00BB) | fr, it, es, pt-PT, el, ru, uk, ar, de-CH; rare in vi, tr, bg |
| Q6 | » … « (U+00BB … U+00AB) | de (novels), da, sl, cs, sk, hr; inner level in hu, pl |
| Q7 | ” … ” and » … » (same mark both sides) | fi, sv; ” ” also da |
| Q8 | " … " and ' … ' (straight) | plain-text fallback in every language; printed norm in id, common in hi, vi, lv |
| Q9 | 「 … 」 and 『 … 』 | ja; ko (vertical or older print) |
| Q10 | 《 … 》 and 〈 … 〉 | ko (North Korea) |

Tag behaviour inside the quote families:

- **Close and reopen** (the tag is outside the marks): en, de, nl, cs, sk, sl, bg, lt, lv, et, da, fi, sv, hr, it, id, hi, tr, ko, ja, el, and es/pt when quotes are used for speech.
- **Tag stays inside one pair, set off by commas only**: fr (« Speech, dit-il. Speech. »).
- **Tag stays inside one pair, set off by dashes**: ru, uk («П, — а. — П».), hu („П – а – п.”), es (rayas inside comillas).
- **Separator between closing mark and tag** varies: comma inside the mark (en-US, id, cs, sk, sl, da, lv), comma outside (de, fi, sv, hr, bg, nl traditional, it variable), comma + dash (lt, ru, uk), dash alone (pl, hu, pt-PT), nothing (ja, ko, tr, it variant). A parser does not need this separator to find the speech; it only needs to strip it from the tag.

**D. Dash families.** A paragraph that starts with a dash is speech up to the first tag boundary or the end of the paragraph. There is never a closing mark at the end of the paragraph.

| Family | Tag delimiting | Languages |
|---|---|---|
| D1 Spaced dash, punctuation + dash | Tag opened by `, —` / `? —` / `! —` / `… —`; speech resumed by `. —` / `, —` / `: —` | ru, uk, lt, lv; sk [unconfirmed] |
| D2 Spaced dash, dash alone | Tag opened by ` – ` with no comma; speech resumed by `. – ` (two sentences) or ` – ` (one sentence, optionally `, – ` in bg, `–,` position variants in pt/hu) | bg, pl, hu, hr, pt, it, vi; ro (variant) |
| D3 Attached dash (raya) | Tag opened by `space—letter`; closed by `letter—` followed by punctuation or space; no closing raya if speech does not resume | es |
| D4 Dash opens speech only; tag set off by comma or by nothing after ? ! | Speech resumed with a new dash (fi always; sv, da optionally) or with no mark (fr; sv variant) | fr, fi, sv, da, tr, el, ro (traditional), en (Joyce) |

Common to all dash families:

- Lead-in narration ending in a colon (or, in tr, a comma) on the previous line announces speech. In hr, it, lv and lt the speech may follow the colon on the same line (`: – Speech`).
- A paragraph in a dialogue passage that does not start with a dash is narration.
- When narration follows speech inside the same paragraph without a speech verb (pl, bg, es, pt, hr), it is still delimited like a tag, with a capital letter after the dash.

**C. CJK corner brackets** (ja; ko alternative). No spaces; the tag follows the closing bracket directly; nested level uses the white brackets; no continuation marks; the final full stop is usually omitted before the closing bracket in Japanese.

**M. Mixed systems inside one book.** Dash languages still use quotes for thoughts, quotations, titles and a single spoken line embedded in narration (ru, uk, bg, pl, hu, es, pt, fr, lt, ro). French convention 2 combines one guillemet pair with dashes inside it. A book must be parsed with both a dash rule set and a quote rule set active.

### 4.2 Characters the parser must recognise

**Opening marks**

| Char | Code point | Opens in |
|---|---|---|
| “ | U+201C | Q1 (also closes Q3; either role in ar) |
| ‘ | U+2018 | Q2 (also closes ‚ ‘) |
| „ | U+201E | Q3, Q4 |
| ‚ | U+201A | inner level of Q3, Q4 (looks like a comma; often typed as U+002C) |
| « | U+00AB | Q5 (closes Q6) |
| » | U+00BB | Q6, Q7 (closes Q5); continuation mark at paragraph start in es, el, older fr |
| ‹ | U+2039 | inner level of Q5 (fr-CH, de-CH); closes › ‹ |
| › | U+203A | inner level of Q6 |
| ” | U+201D | Q7 (fi, sv, da); wrong-direction opener in ar and in badly converted files |
| ’ | U+2019 | inner level in fi, sv |
| ‟ | U+201F | traditional Greek inner opener |
| " | U+0022 | Q8 |
| ' | U+0027 | Q8 |
| 「 | U+300C | Q9 (vertical form ﹁ U+FE41) |
| 『 | U+300E | Q9 (vertical form ﹃ U+FE43) |
| 《 | U+300A | Q10 |
| 〈 | U+3008 | Q10 |
| （ | U+FF08 | ja thoughts [unconfirmed] |
| ＂ | U+FF02 | full-width straight quote in CJK plain text |

**Closing marks**

| Char | Code point | Closes |
|---|---|---|
| ” | U+201D | Q1, Q4, Q7 |
| ’ | U+2019 | Q2, ‚ ’, fi/sv inner; also the apostrophe |
| “ | U+201C | Q3 |
| ‘ | U+2018 | ‚ ‘ (de, cs, sk, sl, lt inner) |
| » | U+00BB | Q5, Q7 |
| « | U+00AB | Q6 |
| › | U+203A | ‹ › |
| ‹ | U+2039 | › ‹ |
| " | U+0022 | Q8 |
| ' | U+0027 | Q8 |
| 」 | U+300D | Q9 (vertical form ﹂ U+FE42) |
| 』 | U+300F | Q9 (vertical form ﹄ U+FE44) |
| 》 | U+300B | Q10 |
| 〉 | U+3009 | Q10 |
| ） | U+FF09 | ja thoughts [unconfirmed] |

**Dash characters**

| Char | Code point | Use |
|---|---|---|
| — | U+2014 em dash | ru, uk, es, pt, fr, it, pl, ro, tr, lv, bg, el, vi |
| – | U+2013 en dash | fi, sv, da, hu, hr, lt, pl, bg, it, el, vi, tr, ro, fr, lv |
| ― | U+2015 horizontal bar | the dedicated quotation dash: el, ro, en; doubled in ja |
| - | U+002D hyphen-minus | fallback for any dash; default in ar and vi plain text |
| -- / --- | U+002D ×2 / ×3 | ASCII fallback for the em dash |
| ‒ | U+2012 figure dash | occasional substitute |
| − | U+2212 minus sign | occasional substitute (the Swedish name "pratminus" invites it) |
| ‐ ‑ | U+2010, U+2011 | hyphens; treat like U+002D when spaced at paragraph start |
| ⸺ | U+2E3A two-em dash | occasional in fr, ja |

Not dashes: ー U+30FC (katakana prolonged-sound mark), ─ U+2500 (box drawing, sometimes typed as a dash in ja), ـ U+0640 (Arabic tatweel), _ U+005F.

**Spaces and adjacent punctuation**

- U+00A0 no-break space and U+202F narrow no-break space inside « » and before ? ! ; : in French; after the dialogue dash in sv and fi; optionally inside « » in vi. U+2009 thin space in typeset files. Treat all as a space when testing "spaced dash" and strip them from the edges of speech.
- U+3000 ideographic space in CJK.
- Sentence-final marks that can precede a tag: . ! ? … (U+2026) and ASCII `...`; ja 。 U+3002, ？ U+FF1F, ！ U+FF01; hi । U+0964; ar ؟ U+061F, ، U+060C; el `;` U+003B / U+037E as question mark; es ¿ U+00BF and ¡ U+00A1 as openers.

**ASCII fallbacks**

| Fallback | Stands for |
|---|---|
| << … >> | « … » |
| >> … << | » … « |
| ,, … '' or ,, … " | „ … “ / „ … ” |
| `` … '' | “ … ” (TeX-style) |
| -- or --- or spaced - | dash |
| " … " | any double pair |
| ' … ' | any single pair |

### 4.3 Ambiguities and suggested resolutions

1. **Apostrophe versus single quote (’ U+2019, ' U+0027).** Affects en, nl, fi, sv, tr, uk, fr, it, id.
   Resolution: a ’ or ' with a letter on both sides is always an apostrophe. A ’ after a letter and before a space or punctuation is a closing quote only if a single-quote span is open; otherwise it is a trailing apostrophe (dogs’, Hans’). A ‘ or ' before a letter with no open span is an opening quote unless the following token is in a per-language elision list (en: ’tis, ’twas, ’em, ’cause, ’n’; nl: ’s, ’t, ’n, ’m, ’k). Only attempt single-quote pairing at all when the book's dominant style is single quotes (decide per book, see 9).

2. **Same character opens and closes (" ' ” »).** Affects Q7 and Q8.
   Resolution: pair by alternation, resetting the state at every paragraph break. Use adjacency as a check: an opening mark follows a space, a line start or an opening bracket and precedes a letter; a closing mark follows a letter or punctuation and precedes a space, punctuation or the line end. If parity and adjacency disagree, trust adjacency.

3. **Marks whose role flips between languages (“ U+201C; « » versus » «; ” as opener).**
   Resolution: do not hard-code roles per language code. Keep a table of candidate pairs per language and choose the pair per book from counts (see 9). de, da, cs, sl, hr need both guillemet orientations available; ar needs both orders of “ ”.

4. **Unclosed quote at paragraph end.** Either a multi-paragraph speech (en, nl: each paragraph reopens; fr: « de suite) or a typo.
   Resolution: if a paragraph opens a quote and does not close it, and the next paragraph begins with the same opening mark (en, nl, fr) or with a closing/continuation mark » (es, el, older fr), treat the first paragraph as speech to its end and the next as a continuation by the same speaker. Never carry an open quote across a paragraph break in any other case. A leading » in es, el or fr text is a continuation mark, not the start of a Q6 pair.

5. **Quoted titles, terms, scare quotes and thoughts in narration.** Same marks as speech in every quote family; in dash languages quotes are mostly not dialogue.
   Resolution: the deterministic layer can only apply weak signals. Likely speech: the span is adjacent to a tag (a speech verb within the same sentence, a preceding colon, a following comma + verb), or it contains sentence-final punctuation, or it is the whole paragraph. Likely not speech: a short span without internal punctuation embedded mid-sentence, not adjacent to a speech verb. Thought verbs (thought, pensó, подумал, dachte, pomyślał) mark the span as thought. Korean ‘ ’ is thought by rule. Pass the uncertain spans to the LLM stage rather than guessing.

6. **Which mid-line dash opens a tag and which resumes speech.**
   Resolution by family:
   - D1 (ru, uk, lt, lv): a dash preceded by `,` `!` `?` `…` opens a tag when the state is "in speech"; a dash preceded by `.` `,` `:` closes the tag when the state is "in tag". Keep the state machine strict: speech → tag → speech.
   - D2 (bg, pl, hu, hr, pt, it, vi): alternate on spaced dashes. Confirm a tag-open with the following token: a lower-case speech verb, or a capital letter after sentence-final punctuation. Confirm a resume with the preceding `.` `,` `:` or with the tag being a short clause.
   - D3 (es): use spacing only. `space—X` opens, `X—` closes. If the opened tag is not closed before the paragraph ends, it runs to the paragraph end.
   - D4 (fr, fi, sv, da, tr, el, ro): the tag starts at `,` `?` `!` `…` followed by a lower-case clause whose first or second word is a speech verb (maintain a verb lexicon per language; in fr look for the inverted form with a hyphen: dit-il, demanda-t-elle). The tag ends at a following dash (fi, sv, da) or at the end of its clause or sentence (fr, sv without dash, tr, el, ro). What follows a tag that ended with a period and no dash is undecidable (see the Swedish examples in 3.28); default to speech in fr and to narration in sv/da/tr, and flag it.

7. **Dash as ordinary punctuation inside speech or narration.**
   Resolution: in narration paragraphs (no leading dash, no open quote) every dash is ordinary. Inside a dash-opened paragraph, a dash pair enclosing a short span with no speech verb and lower-case text on both sides is probably a parenthetical in the speech; in D1 an ordinary dash is usually not preceded by a comma. Greek and Spanish parenthetical dashes are attached to the enclosed text on both sides (–ελπίζω–, —aside—); the Spanish case is identical in shape to a tag and needs the verb lexicon. A dash between digits or inside a word (ranges, compounds, vi transliterations) is never a dialogue dash. When the dash count in a paragraph does not fit the family pattern, flag the paragraph for the LLM stage.

8. **Hyphen-minus or en dash typed for the em dash; double hyphen.**
   Resolution: normalise before parsing. A `-`, `--`, `–`, `—`, `―`, `‒` or `−` at paragraph start (after optional indentation) followed by a space or, for es and tr, directly by a letter is a dialogue dash, except when the line looks like a list item (several consecutive short lines with no sentence punctuation) or a negative number. In mid-line, treat a hyphen-minus as a dash only when it has a space on both sides, or matches the Spanish attached pattern inside a dash-opened paragraph.

9. **Mixed or unknown convention in one book.**
   Resolution: profile the book first. Count paragraphs that begin with a dash and count occurrences of each candidate opening/closing pair. Derive: the dialogue dash character(s), whether dialogue is dash-based, quote-based or both, the primary quote pair and its orientation, and whether single quotes are primary. Use the language code only to order the candidates and to pick the tag-delimiting family (D1–D4). Then parse with both rule sets active: dash rules for dash-opened paragraphs, quote rules everywhere.

10. **Straight-quote and ASCII fallbacks.**
    Resolution: map `<<`/`>>`, `,,`, ``` `` ```, `''` to their typographic equivalents before pairing; then treat " and ' by rule 2 and rule 1.

11. **French guillemets enclosing several speakers.**
    Resolution: inside a « … » span that crosses line breaks, a line-initial dash starts a new speaker's speech; the span remains open across those paragraphs until ». This is the only case where an open quote legitimately crosses paragraphs without a continuation mark. Tags inside it are found by the D4 heuristic.

12. **Inner quotes inside speech.**
    Resolution: once a speech span is open, treat any different pair inside it as nested content (it stays part of the speech). A closing mark of the outer pair that immediately follows the inner closing mark (”’ , ’” , »“) closes the outer span.

13. **Right-to-left text (ar).**
    Resolution: work on logical order. Accept « … » in logical order and also the reversed logical order » … « produced by keyboards that insert the visually expected glyph; accept both orders of “ ”. Tag lexicon and colon rule (`قال …:`) are the main cues for dash-less, quote-less dialogue.

14. **Greek question mark.**
    Resolution: in el, treat `;` (U+003B, U+037E) as a sentence-final question mark when locating tags and when splitting sentences.

15. **Lookalike characters.** ‚ (U+201A) versus comma, ′ ″ (primes) versus quotes, ー versus dash.
    Resolution: a comma immediately before a letter at a position where an opening mark is expected, with a matching ‘ or ’ later in the sentence, is a low single quote. Primes after digits are units. ー between kana is a vowel-length mark.

## 5. Unconfirmed items

The following could not be verified from a source fetched during this research. They are stated in the sections above as marked.

1. **Korean**: any use of a dash (줄표) to introduce dialogue. Korean examples are constructed.
2. **Japanese**: （ ） for unspoken thoughts; ―― inside dialogue; the "no 。 before 」" rule is confirmed only by learner-oriented sources, not by an official style guide.
3. **Arabic**: which convention is dominant in modern novels; the bidi-mirroring description comes from Unicode properties, not from a fetched page.
4. **Czech**: whether the codified norm allows a dash to introduce direct speech; only typography hand-outs mention it.
5. **Danish**: the text of Retskrivningsreglerne §§ 58–59 was not retrieved; how speech resumes after a tag in the dash convention.
6. **German**: rule for speech continuing over several paragraphs.
7. **Greek**: how a tag is delimited after dash-introduced speech in current publishing (nothing, comma, or second dash); the relative frequency of dash and « » in fiction.
8. **Spanish**: the RAE "comillas" entry returned HTTP 403; the statements on comillas for thoughts, rayas inside comillas and comillas de seguir (») are given from memory of the DPD / Ortografía 2010 and from Wikipedia's table note.
9. **Estonian**: comma position relative to the closing mark; any dash-dialogue convention. Estonian examples are constructed.
10. **Hindi**: dash conventions in fiction (speaker – speech; बोला— speech); danda placement relative to the closing quote.
11. **Hungarian**: comma position when a tag interrupts a single sentence in the dash convention.
12. **Lithuanian**: the VLKK rules page returned HTTP 403; the detailed rules come from a secondary educational site.
13. **Dutch**: the Onze Taal advice pages returned HTTP 404; comma-inside placement with ‘ ’ and the dominance of single quotes in novels rest on one secondary source and general observation.
14. **Romanian**: how the tag is delimited after a dialogue dash in current publishing (comma versus second dash) and how speech resumes.
15. **Slovak**: tag delimiting in the dash variant.
16. **Slovene**: any dash-introduced convention; whether „ “ is used in current fiction.
17. **Turkish**: speech resumed after a tag in the dash convention; whether a space follows the dash.
18. **Vietnamese**: speech resumed after a tag in the dash convention; which of dash and quotes is more frequent in current fiction.
19. **Latvian**: which typographic quote pair current publishers prefer („ ” versus “ ”); the source examples use straight quotes.
20. Sources that blocked automated fetching (HTTP 403/404) and were therefore not read directly: rae.es/dpd/comillas, vlkk.lt, beron.mon.bg, sproget.dk, onzetaal.nl, bg.wikipedia.org "Пряка реч", el.wikipedia.org "Εισαγωγικά", et.wikipedia.org "Otsekõne".
