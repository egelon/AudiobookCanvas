package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import androidx.annotation.NonNull;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.nimbusbg.audiobookcanvas.data.extraction.OpenRouterClient;
import com.nimbusbg.audiobookcanvas.util.ApiKeyPreferences;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.analysis.SemanticVocabulary;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdateResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.CharacterLinesResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.ChunkExtractionResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.GptChatMessage;
import com.nimbusbg.audiobookcanvas.data.network.GptChatRequest;
import com.nimbusbg.audiobookcanvas.data.network.GptResponseFormat;
import com.nimbusbg.audiobookcanvas.data.network.GptTextToSpeechRequest;
import com.nimbusbg.audiobookcanvas.data.network.SceneDetectionResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.SceneTranslationResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.TextLanguageResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.TranslationLine;
import com.nimbusbg.audiobookcanvas.data.singletons.OkHttpSingleton;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import okhttp3.Response;

public class GptApiRepository
{
    /** The OpenAI chat model for every analysis call (NER, scenes, cast, language, translation). A reasoning model: low effort, max_completion_tokens. */
    public static final String TEXT_MODEL = "gpt-6.2-sol";

    private String openaiCompletionsEndpoint;
    private String openaiSpeechEndpoint;
    private String openaiModelsEndpoint;
    private char dialogueStartChar, dialogueEndChar;

    Context appContext;
    
    public GptApiRepository(Application application)
    {
        this.appContext = application.getApplicationContext();
        this.openaiCompletionsEndpoint = application.getString(R.string.openai_completions_endpoint);
        this.openaiSpeechEndpoint = application.getString(R.string.openai_speech_endpoint);
        this.openaiModelsEndpoint = application.getString(R.string.openai_models_endpoint);
    }
    
    public void setDialogueStartChar(char dialogueStartChar) { this.dialogueStartChar = dialogueStartChar; }
    public void setDialogueEndChar(char dialogueEndChar) { this.dialogueEndChar = dialogueEndChar; }

    /** True when the user has configured an OpenAI API key (drives LLM-vs-on-device scene analysis). */
    public boolean hasApiKey() { return !apiKey().isEmpty(); }

    /**
     * The OpenAI key, read from the vault at each use (never cached), so the singleton orchestrator sees a key the
     * user changed in Settings. Trimmed, like the check Settings ran on it.
     */
    private String apiKey() { return ApiKeyPreferences.getApiKey(appContext); }
    
    private GptChatRequest createCompletionRequestBody(String text, String roster, String precedingContext)
    {
        GptChatRequest requestBody = new GptChatRequest();

        // adding params to json object.

        requestBody.setModel(TEXT_MODEL);
        requestBody.setResponse_format(new GptResponseFormat(new CharacterLinesResponseSchema().getSchema()));

        String namedEntityRecognitionPrompt = "You are a Named Entity Recognition web server. Perform Named Entity Recognition on the following text fragment, following these rules. " +
                "This symbol always marks the start of a dialogue line: \"" + dialogueStartChar + "\". " +
                "This symbol always marks the end of a dialogue line: \"" + dialogueEndChar + "\". " +
                "Narration lines never start with the symbol for the start of a dialogue line. " +
                "If a line does not start with the \"" + dialogueStartChar + "\" symbol, this means it is a narration line. " +
                "A Narration line may start with a space. " +
                "Narration lines are always read by the Narrator character. " +
                "They are never read by any other character. " +
                "Always mark narration lines with the Narrator character. " +
                "Dialogue lines are always read by some other character, different from the Narrator. " +
                "Any text that appears between the dialogue start symbol \"" + dialogueStartChar + "\" and the dialogue end symbol \"" + dialogueEndChar + "\" can NEVER be spoken by the Narrator - it is always spoken by some other character. " +
                "Never attribute such text to the Narrator, even when you are unsure who the speaker is (use Unknown instead). " +
                "If you see a dialogue line, but cannot infer the character's name from the context of the rest of the text, use Unknown as the name of the character. " +
                "Each dialogue or narration story line always starts on a new line. " +
                "Examples: \n" +
                "\\u201CHello!\\u201D - this is a dialogue line, spoken by a character. \n" +
                " he said. - this is a narration line, spoken by the Narrator. \n" +
                "His face was impassive. - this is also a narration line, spoken by the Narrator. \n" +
                "Your response needs to be well-formed JSON. " +
                "The first element is an array, called 'characterLines'. " +
                "Each object from this array contains a 'reasoning', a 'line', a 'character', a 'surface_form', a 'canonical_name', an 'is_new_entity' and a 'confidence' attribute, in that order. " +
                "The 'reasoning' attribute comes FIRST and must contain a short justification of who speaks this line and why - explicitly state whether it is narration or dialogue, and if dialogue, which character speaks it and what evidence supports that. " +
                "You MUST write the 'reasoning' before deciding the 'character': use it to think through the attribution so you do not mislabel a character's dialogue line as the Narrator. " +
                "The 'line' attribute contains a copy of the corresponding text line from the input. " +
                "The end of this text line is always marked with the new line symbol. " +
                "Do not change this text line in any way - copy it verbatim from the input! " +
                "Do not split long input lines into multiple character lines! " +
                "You are given a roster of characters already identified earlier in this same book, in the [Known characters roster] section below. " +
                "The roster lists, one per line, each canonical character name, their gender, and any known aliases (alternative surface forms). " +
                "For each line you must map the speaker to this roster: " +
                "'surface_form' is the exact name or descriptor used for the speaker in this fragment (for example 'the man', 'Bob', 'Mr. Marley'); " +
                "'canonical_name' is the roster canonical name if the speaker matches a roster entry by its canonical name OR any listed alias - copy it exactly; otherwise provide your best canonical name for this newly introduced character; " +
                "'is_new_entity' is true only if the speaker does NOT correspond to any existing roster entry, and false otherwise; " +
                "'confidence' is a number between 0 and 1 expressing your confidence in the attribution. " +
                "Set the 'character' attribute equal to 'canonical_name'. " +
                "For narration lines use 'Narrator' for 'character', 'canonical_name' and 'surface_form', with 'is_new_entity' false and 'confidence' 1. " +
                "If the roster is empty, treat every distinct character as new (is_new_entity true). " +
                "There must be exactly as many character lines in your output, as there are lines in the input. " +
                "After the 'characterLines' array, there needs to be a 'characters' array. " +
                "There must be exactly as many objects in this array, as the number of unique canonical character names in the 'canonical_name' attributes from the 'characterLines' array, except the Narrator. " +
                "Each object of the 'characters' array contains 2 attributes - 'character' and 'gender'. " +
                "The 'character' attribute contains the unique canonical name of a character, except the Narrator. " +
                "The 'gender' contains the inferred gender of that character from the text fragment's context.\n" +
                "You may be given a [Preceding context] section containing the lines immediately BEFORE the input fragment. " +
                "Use it ONLY to attribute speakers and keep dialogue continuity across the boundary. " +
                "NEVER copy, annotate, or include any [Preceding context] line in your output. " +
                "Your 'characterLines' must correspond ONLY to the [Input] lines, exactly one per input line.\n";

        String rosterSection = "\n[Known characters roster]\n" +
                ((roster == null || roster.trim().isEmpty()) ? "(none yet)\n" : roster);
        String systemPrompt = namedEntityRecognitionPrompt + rosterSection;

        List<GptChatMessage> messages = new ArrayList<>();

        // Create the system message object (fixed instructions + roster = the cacheable leading prefix).
        messages.add(new GptChatMessage("system", systemPrompt));

        String prompt = "";
        // Read-only preceding context from the previous block (omitted entirely when blank).
        if (precedingContext != null && !precedingContext.trim().isEmpty())
        {
            prompt = prompt.concat("[Preceding context]\n").concat(precedingContext).concat("\n");
        }
        prompt = prompt.concat("[Input]\n");
        prompt = prompt.concat(text);
        prompt = prompt.concat("\n[Output]");

        // Create the second message object (variable block text - kept LAST).
        messages.add(new GptChatMessage("user", prompt));

        requestBody.setMessages(messages);
        // gpt-6.2-sol is a reasoning model: use reasoning_effort + max_completion_tokens
        // (it rejects temperature/top_p/penalties/max_tokens).
        requestBody.setReasoning_effort("low");
        // Headroom for large (~5,000-token) blocks: line-by-line NER output runs ~2-2.5x the input,
        // so the old 16K cap could truncate (finish_reason=length -> block ERROR). the model allows far more.
        requestBody.setMax_completion_tokens(32000);
        return requestBody;
    }

    public void getCompletion(String text, String roster, String precedingContext, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = createCompletionRequestBody(text, roster, precedingContext);
        enqueueCompletion(requestBody, "tag: " + tag, responseListener);
    }
    
    // Dedicated scene-detection call (separate from NER so neither response is oversized).
    // Used only when an OpenAI key is present; the free tier uses OnDeviceSceneAnalyzer instead.
    // Returns ONLY a 'scenes' array (SceneDetectionResponseSchema), parsed by LlmSceneAnalyzer.
    public void detectScenes(String text, String precedingContext, String openSceneHint, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel(TEXT_MODEL);
        requestBody.setResponse_format(new GptResponseFormat(new SceneDetectionResponseSchema().getSchema()));

        String sceneDetectionPrompt =
                "You segment a fragment of a novel into SCENES for background-music selection. " +
                "A scene is a contiguous stretch of the [Input] with a single emotional atmosphere/setting; " +
                "split the fragment into scenes wherever the mood, location or situation clearly changes. " +
                "Number the [Input] lines starting at 0 for the FIRST input line (do NOT count [Preceding context] lines). " +
                "Your response MUST be well-formed JSON containing a top-level 'scenes' array. " +
                "Each scene object has, in this order: 'start_line' and 'end_line' (0-based indices of the first and LAST input line of the scene; 'end_line' is INCLUSIVE, so a one-line scene has start_line == end_line; scenes must be ordered, non-overlapping and together cover every input line); " +
                "'valence' (a number in [-1,1]: -1 very negative/unpleasant, +1 very positive/pleasant); " +
                "'arousal' (a number in [0,1]: 0 calm/still, 1 highly intense/energetic); " +
                "'primary' and 'secondary' (one or two short atmosphere words, e.g. 'tension','calm','wonder' - your best guess; advisory only); " +
                "'description' (a short phrase naming the setting/mood); " +
                "'participants' (an array of the canonical character names present in the scene; may be empty); " +
                "'continues_open' (a boolean) and 'open_at_end' (a boolean). " +
                "Set 'continues_open' to true ONLY on the FIRST scene, and only when it directly continues the carried-over open scene described below (if any); it must be false on every other scene. " +
                "Set 'open_at_end' to true ONLY on the LAST scene, and only when that scene clearly continues past the end of this fragment (not yet resolved); it must be false on every other scene. " +
                "Use any [Preceding context] only for continuity; never emit scenes for it.\n";

        String hintSection = (openSceneHint == null || openSceneHint.trim().isEmpty())
                ? "[Open scene carried over]\n(none)\n"
                : "[Open scene carried over]\n" + openSceneHint + "\n";

        List<GptChatMessage> messages = new ArrayList<>();
        messages.add(new GptChatMessage("system", sceneDetectionPrompt + hintSection));

        String prompt = "";
        if (precedingContext != null && !precedingContext.trim().isEmpty())
        {
            prompt = prompt.concat("[Preceding context]\n").concat(precedingContext).concat("\n");
        }
        prompt = prompt.concat("[Input]\n").concat(text).concat("\n[Output]");
        messages.add(new GptChatMessage("user", prompt));

        requestBody.setMessages(messages);
        requestBody.setReasoning_effort("low");
        // Scenes-only output is far smaller than NER; 16K is ample headroom.
        requestBody.setMax_completion_tokens(16000);

        enqueueCompletion(requestBody, "tag: " + tag + " (scenes)", responseListener);
    }

    public void getTextLanguage(String textSample, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel(TEXT_MODEL);
        requestBody.setResponse_format(new GptResponseFormat(new TextLanguageResponseSchema().getSchema()));
        String languageRecognitionPrompt = "You are a language recogniser service. You need to recognise the language of the following snippet of text.\n"+
                "Your response needs to be a well-formed JSON, containing an object with the following properties: \n"+
                "'language' - this property must contain the ISO 639 alpha-2 code of the language that the text snippet is written in. Here are all the possible values for this property:\n"+
                "en_US, en_GB, fr_FR, de_DE, es_ES, pt_PT, it_IT, ru_RU, bg_BG, el_GR\n"+
                "Here is the text snippet:";
        
        List<GptChatMessage> messages = new ArrayList<>();
        // Create the system message object
        messages.add(new GptChatMessage("system", languageRecognitionPrompt));
    
        // Create the second message object
        messages.add(new GptChatMessage("user", textSample));
    
        requestBody.setMessages(messages);
        // gpt-6.2-sol reasoning model: reasoning_effort + max_completion_tokens instead of
        // the unsupported temperature/top_p/penalties/max_tokens.
        requestBody.setReasoning_effort("low");
        requestBody.setMax_completion_tokens(4000);

        enqueueCompletion(requestBody, "tag: " + tag, responseListener);
    }
    
    // Incremental cast growth: given the PREVIOUS chunk (context only), the CURRENT chunk, and the
    // cast discovered so far, return the COMPLETE updated cast (canonical_name + aliases + gender + age).
    // Reconciles surface forms across the chunk boundary and adds people first seen in the current chunk.
    public void updateCast(String previousChunk, String currentChunk, String currentRoster, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel(TEXT_MODEL);
        requestBody.setResponse_format(new GptResponseFormat(new CastUpdateResponseSchema().getSchema()));

        String castUpdatePrompt =
                "You maintain the cast of characters for a novel that is being read one chunk at a time, in order. " +
                "You are given the PREVIOUS chunk (context only), the CURRENT chunk, and the CURRENT CAST discovered so far. " +
                "Return the COMPLETE updated cast as a list of distinct people. " +
                "For each person give: 'canonical_name' (the best display name - prefer the fullest/most formal form seen so far); " +
                "'aliases' (EVERY current-cast name that refers to this person, copied EXACTLY as given in the current cast); " +
                "'gender' (male, female, or unknown); and 'age' (child, young, adult, or old; use unknown only if it truly cannot be guessed). " +
                "Rules: " +
                "(1) Merge names that denote the SAME individual - a short name vs. its fuller form (e.g. 'Jaina' vs. 'Jaina Proudmoore'), " +
                "nicknames and diminutives (e.g. 'Bob' vs. 'Robert'), and a name with vs. without a title (e.g. 'Lady Jaina' vs. 'Jaina'). " +
                "(2) If an existing cast entry is an unnamed descriptor (e.g. 'the sorceress', 'a man') and the current or previous chunk " +
                "reveals their real name, set 'canonical_name' to that real name and keep the descriptor in 'aliases'. " +
                "(3) If a person's gender was unknown and the context now reveals it, set it. " +
                "(4) Add brand-new people who first appear in the current chunk (their 'aliases' may be empty or contain only the surface form used). " +
                "(5) NEVER merge two DISTINCT people who merely share a surname or family name (fathers and sons, siblings, spouses and other " +
                "relatives are DIFFERENT people); NEVER merge on a shared title alone; when unsure, keep them SEPARATE. " +
                "(6) NEVER include the Narrator and never treat narration as a character. " +
                "(7) Every name in the current cast must appear in exactly one entry's 'aliases'. " +
                "Use your knowledge of how names and stories work, not just spelling.";

        List<GptChatMessage> messages = new ArrayList<>();
        messages.add(new GptChatMessage("system", castUpdatePrompt));

        String userPrompt = "";
        // Read-only previous chunk for cross-boundary context (omitted entirely when blank).
        if (previousChunk != null && !previousChunk.trim().isEmpty())
        {
            userPrompt = userPrompt.concat("[Previous chunk]\n").concat(previousChunk).concat("\n\n");
        }
        // Cast discovered so far (omitted entirely when blank).
        if (currentRoster != null && !currentRoster.trim().isEmpty())
        {
            userPrompt = userPrompt.concat("[Current cast]\n").concat(currentRoster).concat("\n\n");
        }
        userPrompt = userPrompt.concat("[Current chunk]\n").concat(currentChunk).concat("\n[Output]");
        messages.add(new GptChatMessage("user", userPrompt));

        requestBody.setMessages(messages);
        requestBody.setReasoning_effort("low");
        requestBody.setMax_completion_tokens(8000);

        enqueueCompletion(requestBody, "tag: " + tag, responseListener);
    }

    // Unified per-chunk extraction: a single gpt-6.2-sol reasoning call that returns book_profile,
    // cast, scene_breakdown (with sound_cues) and ner_block at once - replacing the separate
    // profiling/cast/scene/NER round-trips. Given the PREVIOUS chunk (context only), the CURRENT
    // chunk, the running roster and the carry-state (previous open scene + prior genre reasoning),
    // it returns the full reconciled result for the current chunk (ChunkExtractionResponseSchema).
    public void extractChunk(String previousChunk, String currentChunk, String rosterJson,
                             String carryStateJson, String tag, ApiResponseListener listener)
    {
        enqueueCompletion(buildExtractChunkRequest(previousChunk, currentChunk, rosterJson, carryStateJson),
                "tag: " + tag + " (extract)", listener);
    }

    // The exact extraction request (prompt + strict schema), with no network or key involved.
    // Static so the debug-only LlmSpikeActivity can run the SAME request on an on-device model.
    public static GptChatRequest buildExtractChunkRequest(String previousChunk, String currentChunk,
                                                          String rosterJson, String carryStateJson)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel(TEXT_MODEL);
        requestBody.setResponse_format(new GptResponseFormat(new ChunkExtractionResponseSchema().getSchema()));

        String extractionPrompt =
                "You are a book-processing extractor. A novel is read one chunk at a time, in order. " +
                "For the CURRENT chunk you return a single well-formed JSON object with four sections: " +
                "'book_profile', 'cast', 'scene_breakdown' and 'ner_block'.\n" +
                "[book_profile] Refine the book's 'language' (ISO code, e.g. en_US, bg_BG), 'title', 'author' and 'genre'. " +
                "Give a 'genre_confidence' in [0,1]. Maintain a CONCISE running 'genre_reasoning' (carried over below) - a few " +
                "sentences that you REFINE as you see more of the book, folding in new observations and dropping ones that no longer " +
                "hold, rather than endlessly appending to an ever-growing text; you may be less sure of the genre early on, so keep " +
                "refining it as more of the book is seen. Also give 'narration_pov': 'first_person' when the book is narrated by a " +
                "character inside the story, 'third_person' when an outside narrator tells it, or 'mixed' when the book alternates " +
                "point of view; refine it across chunks like the genre.\n" +
                "[cast] Return the FULL reconciled cast as a list of distinct people. For each give 'canonical_name' (the fullest/most " +
                "formal form seen so far), 'aliases' (every surface form/name that refers to this person), 'gender' (male, female or " +
                "unknown), 'age' (child, young, adult, old or unknown), 'role' (protagonist, antagonist, deuteragonist, mentor, " +
                "love_interest, ally, foil, comic_relief or other) and 'prominence' (major, secondary, minor or background). " +
                "NEVER drop an existing roster name: every person already in the roster below must still appear (merged into an entry's " +
                "'canonical_name' or 'aliases'). Merge names that denote the SAME individual; NEVER merge two DISTINCT people who merely " +
                "share a surname or title. Never include the Narrator.\n" +
                "[scene_breakdown] Split the CURRENT chunk into ordered, non-overlapping scenes that together cover every input line. " +
                "Segment FINELY: cut wherever the location, time, participants, activity or emotional beat shifts - even within one " +
                "conversation when its mood turns (e.g. banter souring into a threat). A scene is a single sustained atmosphere, not a " +
                "whole chapter; when unsure whether a shift is big enough, prefer to split. A chunk should normally yield several " +
                "scenes - return a single scene only when the chunk is genuinely uniform in setting and mood from start to end. " +
                "Number the current-chunk lines starting at 0 for the FIRST current-chunk line (do NOT count the previous chunk). " +
                "Each scene has 'start_line' and 'end_line' (0-based, INCLUSIVE, within the current chunk; a one-line scene has " +
                "start_line == end_line), 'valence' (a number in [-1,1]), 'arousal' (a number in [0,1]), 'description' (a short " +
                "setting/mood phrase), 'participants' (canonical character names present; may be empty), 'continues_open' (true ONLY on " +
                "the FIRST scene and only when it directly continues the carried-over open scene; false otherwise), 'open_at_end' (true " +
                "ONLY on the LAST scene and only when it clearly continues past the end of this chunk; false otherwise), " +
                "'pov_character' (the canonical cast name whose first-person perspective narrates this scene - internal monologue " +
                "counts; it MUST be a name from the cast list; use an empty string for a scene narrated in third person; dual-POV " +
                "books typically alternate the POV character per scene or chapter) and 'sound_cues'. " +
                "Each sound cue has a 'key' (the sound to play), a 'role' (bed or oneshot), an 'intensity' (1-10), a 'prominence' (1-10), a " +
                "'density_per_min' and a 'distance' (far, mid or near). Every sound cue 'key' MUST be chosen ONLY from the allowed " +
                "vocabulary listed at the end of these instructions - never invent a key outside that list.\n" +
                "[ner_block] Produce line-by-line speaker attribution for the CURRENT chunk, exactly one entry per current-chunk line, " +
                "in order. Each entry has 'line' (the input line copied verbatim), 'character', 'surface_form', 'canonical_name', " +
                "'is_new_entity', 'confidence' (a number in [0,1]), 'emotion', 'mood' and 'performance'. Narration lines are spoken by 'Narrator'; dialogue lines are " +
                "spoken by some other character - map each speaker to the cast/roster and do NOT invent new speakers beyond the cast you " +
                "returned. When a dialogue speaker cannot be determined, use 'Unknown' (never the Narrator). " +
                "'emotion' is a voice-acting direction for how the line should be PERFORMED: for a DIALOGUE line, give a short phrase " +
                "(at most ~10 words) describing the speaker's emotional state and delivery in that moment of the scene - emotion, pacing, " +
                "tone, volume (e.g. 'restrained sadness, slower pace, fragile tone', 'barely contained fury, clipped and loud', " +
                "'playful teasing, light and quick', 'whispered urgency'). Derive it from the scene context and the surrounding narration, " +
                "not just the line's own words. For NARRATION lines 'emotion' MUST be an empty string - the Narrator's delivery is never " +
                "directed. Use an empty string too for dialogue that is genuinely neutral.\n" +
                "'mood' is the single best match for the DIALOGUE line's delivery from: angry, contemplative, excited, joyful, mundane, nervous, sad, stern, surprised, tender; empty string for narration. 'performance' is the dialogue line copied EXACTLY (every word and punctuation mark unchanged) with optional voice-acting markup inserted: vocal events <sigh> <laugh> <gasp> <sob> <giggle> <scoff> <growl> <gulp> <um> <pause> placed where they would be heard, and (((word))) around at most one or two words that carry the stress. Use markup sparingly - only where a performer clearly would. Empty string for narration and when no markup fits.\n" +
                "Allowed sound_cues keys: " + SemanticVocabulary.KEYS_CSV;

        List<GptChatMessage> messages = new ArrayList<>();
        messages.add(new GptChatMessage("system", extractionPrompt));

        String userPrompt = "";
        // Running roster (cast discovered so far); omitted entirely when blank.
        if (rosterJson != null && !rosterJson.trim().isEmpty())
        {
            userPrompt = userPrompt.concat("[Current roster]\n").concat(rosterJson).concat("\n\n");
        }
        // Carry-state: previous open scene + prior genre reasoning; omitted entirely when blank.
        if (carryStateJson != null && !carryStateJson.trim().isEmpty())
        {
            userPrompt = userPrompt.concat("[Carry state]\n").concat(carryStateJson).concat("\n\n");
        }
        // Read-only previous chunk for cross-boundary context; omitted entirely when blank.
        if (previousChunk != null && !previousChunk.trim().isEmpty())
        {
            userPrompt = userPrompt.concat("[Previous chunk]\n").concat(previousChunk).concat("\n\n");
        }
        userPrompt = userPrompt.concat("[Current chunk]\n").concat(currentChunk).concat("\n[Output]");
        messages.add(new GptChatMessage("user", userPrompt));

        requestBody.setMessages(messages);
        requestBody.setReasoning_effort("low");
        // Generous cap: the unified response carries four sections at once; capacity is cheap and
        // this prevents truncated JSON (finish_reason=length).
        requestBody.setMax_completion_tokens(32000);

        return requestBody;
    }

    // Per-scene translation (Phase 6, Amendment D): ONE gpt-6.2-sol call translates ONE scene's lines
    // into the target language, with a per-project glossary carried scene-to-scene for name/term
    // consistency. Input = ordered {id, speaker, text} lines + book context + scene description +
    // current glossary; strict output = SceneTranslationResponseSchema ({translations:[{id,text}],
    // glossary_additions:[{source,rendering}]}). The caller (SceneTranslationParser upstream)
    // enforces the all-or-nothing per-scene contract: response ids must exactly match input ids.
    public void translateScene(String targetLangIso, String bookContext, String sceneDescription,
                               String glossaryJson, List<TranslationLine> lines, ApiResponseListener listener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel(TEXT_MODEL);
        requestBody.setResponse_format(new GptResponseFormat(new SceneTranslationResponseSchema().getSchema()));

        String translationPrompt =
                "You are a literary translator. You translate ONE scene of a novel, line by line, into the " +
                "target language given below as an ISO code (e.g. bg_BG is Bulgarian, fr_FR is French). " +
                "Produce a high-quality LITERARY translation suitable to be read aloud: natural, expressive " +
                "prose in the target language, not a word-for-word gloss. " +
                "The input lines are a JSON array of {id, speaker, text} objects, in story order. " +
                "PRESERVE the line boundaries: return EXACTLY one translation per input id - never merge, " +
                "split, drop or add lines, and never invent ids. " +
                "Translate ONLY each line's 'text'; do NOT translate the 'speaker' labels - they are " +
                "metadata, not part of the prose. " +
                "Keep character names and recurring terms CONSISTENT using the [Glossary] below: each entry " +
                "maps a source-language name/term to its established rendering in the target language - " +
                "always reuse the established rendering. When you FIRST encounter a name or recurring term " +
                "that is not in the glossary, transliterate/render it naturally for the target language and " +
                "REPORT that new source-to-rendering pair in 'glossary_additions' so later scenes reuse it; " +
                "leave 'glossary_additions' empty when you introduce none. " +
                "Dialogue punctuation must follow the target language's conventions. " +
                "Your response is a single well-formed JSON object with a 'translations' array (one " +
                "{id, text} object per input id, where 'id' echoes the input line's id and 'text' is its " +
                "translation) and a 'glossary_additions' array (of {source, rendering} objects).";

        List<GptChatMessage> messages = new ArrayList<>();
        messages.add(new GptChatMessage("system", translationPrompt));

        String userPrompt = "[Target language]\n" + targetLangIso + "\n\n";
        // Book context (title/author/genre one-liner); omitted entirely when blank.
        if (bookContext != null && !bookContext.trim().isEmpty())
        {
            userPrompt = userPrompt.concat("[Book context]\n").concat(bookContext).concat("\n\n");
        }
        // Scene description; omitted entirely when blank.
        if (sceneDescription != null && !sceneDescription.trim().isEmpty())
        {
            userPrompt = userPrompt.concat("[Scene description]\n").concat(sceneDescription).concat("\n\n");
        }
        userPrompt = userPrompt.concat("[Glossary]\n")
                .concat((glossaryJson == null || glossaryJson.trim().isEmpty()) ? "(none yet)" : glossaryJson)
                .concat("\n\n");
        userPrompt = userPrompt.concat("[Lines]\n").concat(new Gson().toJson(lines)).concat("\n[Output]");
        messages.add(new GptChatMessage("user", userPrompt));

        requestBody.setMessages(messages);
        requestBody.setReasoning_effort("low");
        // Generous cap: translated prose runs about the size of the input scene; capacity is cheap
        // and this prevents truncated JSON (finish_reason=length) on long scenes.
        requestBody.setMax_completion_tokens(32000);

        enqueueCompletion(requestBody, "tag: translate scene -> " + targetLangIso, listener);
    }

    public void getSpeech(String input, String voice, String tag, ApiResponseListener responseListener)
    {
        getSpeech(input, voice, null, tag, responseListener);
    }

    /**
     * Speech synthesis with an optional performance direction. {@code instructions} carries a
     * short voice-acting direction (emotion, pacing, tone — the per-line 'emotion' the NER pass
     * emits for dialogue); blank/null means no direction and the field is omitted from the
     * request. Requires gpt-4o-mini-tts (tts-1/tts-1-hd reject 'instructions').
     */
    public void getSpeech(String input, String voice, String instructions, String tag, ApiResponseListener responseListener)
    {
        GptTextToSpeechRequest requestBody = new GptTextToSpeechRequest("gpt-4o-mini-tts", input, voice, "mp3");
        if (instructions != null && !instructions.trim().isEmpty())
        {
            requestBody.setInstructions(instructions.trim());
        }
        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiSpeechEndpoint, gson.toJson(requestBody), responseListener);
    }
    
    private void enqueueCompletion(GptChatRequest requestBody, String logLabel, ApiResponseListener listener)
    {
        if (LlmProviderPreferences.usesChain(appContext))
        {
            enqueueCloudCompletion(requestBody, logLabel, listener);
            return;
        }
        Log.d("GptApiRepository", logLabel + "\nrequestBody:\n" + requestBody.toString());
        enqueueRequest(openaiCompletionsEndpoint, new Gson().toJson(requestBody), listener);
    }

    /**
     * A free cloud model is selected (Settings &rarr; Book analysis): the SAME system prompt, user prompt and
     * strict schema go to that provider through {@link CloudLlmRepository#completeJson}, and the reply is handed
     * to the listener wrapped as an OpenAI chat-completions response ({@code choices[0].message.content}), so
     * every caller (language detection, translation) parses it unchanged. The {@link Call} passed back is never
     * executed; it only carries the request.
     */
    private void enqueueCloudCompletion(GptChatRequest requestBody, String logLabel, ApiResponseListener listener)
    {
        JsonObject r = new Gson().toJsonTree(requestBody).getAsJsonObject();
        StringBuilder system = new StringBuilder(), user = new StringBuilder();
        if (r.has("messages"))
        {
            for (JsonElement m : r.getAsJsonArray("messages"))
            {
                JsonObject mo = m.getAsJsonObject();
                String content = mo.has("content") && !mo.get("content").isJsonNull() ? mo.get("content").getAsString() : "";
                ("system".equals(mo.get("role").getAsString()) ? system : user).append(content);
            }
        }
        JsonObject js = r.getAsJsonObject("response_format").getAsJsonObject("json_schema");
        String name = js.has("name") ? js.get("name").getAsString() : "response";
        JsonObject schema = js.getAsJsonObject("schema");
        int maxTokens = r.has("max_completion_tokens") ? r.get("max_completion_tokens").getAsInt() : 8000;
        // Shaped like the OpenAI request it replaces (POST + JSON body): callers may inspect
        // call.request().body() (TextChunkingViewModel logs it), and a body-less GET made that NPE.
        final Request placeholder = new Request.Builder().url(openaiCompletionsEndpoint)
                .post(RequestBody.create(r.toString(), MediaType.get("application/json"))).build();
        final Call call = OpenRouterClient.http().newCall(placeholder);
        Log.d("GptApiRepository", logLabel + " -> " + LlmProviderPreferences.getProvider(appContext));
        CloudLlmRepository.completeJson(appContext, name, system.toString(), user.toString(), schema, maxTokens,
                new CloudLlmRepository.ContentListener()
        {
            @Override
            public void onContent(String json)
            {
                JsonObject message = new JsonObject();
                message.addProperty("role", "assistant");
                message.addProperty("content", json);
                JsonObject choice = new JsonObject();
                choice.addProperty("index", 0);
                choice.add("message", message);
                choice.addProperty("finish_reason", "stop");
                JsonArray choices = new JsonArray();
                choices.add(choice);
                JsonObject completion = new JsonObject();
                completion.add("choices", choices);
                Response response = new Response.Builder().request(placeholder).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK")
                        .body(ResponseBody.create(completion.toString(), MediaType.get("application/json")))
                        .build();
                try
                {
                    listener.OnResponse(call, response);
                }
                catch (IOException e)
                {
                    listener.OnError(call, e);
                }
            }

            @Override
            public void onError(String message)
            {
                listener.OnError(call, new IOException(message));
            }
        });
    }

    private void enqueueRequest(String endpoint, String jsonRequestBody, ApiResponseListener responseListener)
    {
        Request request = OkHttpSingleton.getInstance(appContext).createRequest(endpoint, jsonRequestBody, apiKey());
        OkHttpSingleton.getInstance(appContext).getGptApiClient().newCall(request).enqueue(new Callback()
        {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e)
            {
                responseListener.OnError(call, e);
            }
    
            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                responseListener.OnResponse(call, response);
            }
        });
    }

    /**
     * Checks {@code apiKey} against OpenAI with a cheap, auth-only {@code GET /v1/models}.
     * The key is a PARAMETER (not the stored key) so the check
     * always tests what the user just typed in Settings. The listener gets the raw response;
     * map its status with {@code ApiKeyPreferences.classifyStatus} and close it.
     */
    public void validateApiKey(String apiKey, ApiResponseListener responseListener)
    {
        Request request = OkHttpSingleton.getInstance(appContext).createGetRequest(openaiModelsEndpoint, apiKey);
        OkHttpSingleton.getInstance(appContext).getGptApiClient().newCall(request).enqueue(new Callback()
        {
            @Override
            public void onFailure(@NonNull Call call, @NonNull IOException e)
            {
                responseListener.OnError(call, e);
            }

            @Override
            public void onResponse(@NonNull Call call, @NonNull Response response) throws IOException
            {
                responseListener.OnResponse(call, response);
            }
        });
    }

    public void stopQueuedRequests()
    {
        OkHttpSingleton.getInstance(appContext).cancelAllRequests();
    }
}
