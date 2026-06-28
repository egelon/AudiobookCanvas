package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;

import com.google.gson.Gson;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.ApiResponseListener;
import com.nimbusbg.audiobookcanvas.data.network.CastUpdateResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.CharacterLinesResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.GptChatMessage;
import com.nimbusbg.audiobookcanvas.data.network.GptChatRequest;
import com.nimbusbg.audiobookcanvas.data.network.GptResponseFormat;
import com.nimbusbg.audiobookcanvas.data.network.MergeAdjudicationResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.RosterSweepResponseSchema;
import com.nimbusbg.audiobookcanvas.data.network.GptTextToSpeechRequest;
import com.nimbusbg.audiobookcanvas.data.network.TextLanguageResponseSchema;
import com.nimbusbg.audiobookcanvas.data.singletons.OkHttpSingleton;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Request;
import okhttp3.Response;

public class GptApiRepository
{
    private String openaiCompletionsEndpoint;
    private String openaiSpeechEndpoint;
    private String API_key;
    private char dialogueStartChar, dialogueEndChar;

    Context appContext;
    
    public GptApiRepository(Application application)
    {
        this.appContext = application.getApplicationContext();
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(appContext);
        this.API_key = preferences.getString("openai_API_key", "");
        if(!API_key.isEmpty())
        {
        
        }
        this.openaiCompletionsEndpoint = application.getString(R.string.openai_completions_endpoint);
        this.openaiSpeechEndpoint = application.getString(R.string.openai_speech_endpoint);
    }
    
    public void setDialogueStartChar(char dialogueStartChar) { this.dialogueStartChar = dialogueStartChar; }
    public void setDialogueEndChar(char dialogueEndChar) { this.dialogueEndChar = dialogueEndChar; }
    
    private GptChatRequest createCompletionRequestBody(String text, String roster, String precedingContext)
    {
        GptChatRequest requestBody = new GptChatRequest();

        // adding params to json object.

        requestBody.setModel("gpt-5.4");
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
                "If you see a dialogue line, but cannot infer the character's name from the context of the rest of the text, use Unknown as the name of the character. " +
                "Each dialogue or narration story line always starts on a new line. " +
                "Examples: \n" +
                "\\u201CHello!\\u201D - this is a dialogue line, spoken by a character. \n" +
                " he said. - this is a narration line, spoken by the Narrator. \n" +
                "His face was impassive. - this is also a narration line, spoken by the Narrator. \n" +
                "Your response needs to be well-formed JSON. " +
                "The first element is an array, called 'characterLines'. " +
                "Each object from this array contains a 'line', a 'character', a 'surface_form', a 'canonical_name', an 'is_new_entity' and a 'confidence' attribute. " +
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
        // gpt-5.4 is a reasoning model: use reasoning_effort + max_completion_tokens
        // (it rejects temperature/top_p/penalties/max_tokens).
        requestBody.setReasoning_effort("low");
        // Headroom for large (~5,000-token) blocks: line-by-line NER output runs ~2-2.5x the input,
        // so the old 16K cap could truncate (finish_reason=length -> block ERROR). gpt-5.4 allows 128K.
        requestBody.setMax_completion_tokens(32000);
        return requestBody;
    }

    public void getCompletion(String text, String roster, String precedingContext, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = createCompletionRequestBody(text, roster, precedingContext);
        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiCompletionsEndpoint, gson.toJson(requestBody), responseListener);
    }
    
    public void getTextLanguage(String textSample, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel("gpt-5.4");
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
        // gpt-5.4 reasoning model: reasoning_effort + max_completion_tokens instead of
        // the unsupported temperature/top_p/penalties/max_tokens.
        requestBody.setReasoning_effort("low");
        requestBody.setMax_completion_tokens(4000);

        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiCompletionsEndpoint, gson.toJson(requestBody), responseListener);
    }
    
    // Pass-1 "sweep": lightweight, attribution-free extraction of the DISTINCT character
    // mentions in one fragment as {character, gender}. No roster, no preceding context,
    // no per-line work. Result parses into GptCompletion.characters[] (characterLines stays null).
    public void sweepMentions(String blockText, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel("gpt-5.4");
        requestBody.setResponse_format(new GptResponseFormat(new RosterSweepResponseSchema().getSchema()));

        String sweepPrompt = "You are a character-extraction service for a novel. " +
                "List EVERY distinct character that appears or is mentioned in the following text fragment. " +
                "Do NOT attribute lines, do NOT copy any text, do NOT analyse the fragment line by line. " +
                "Return each character only once, using the clearest name or descriptor used for them in the fragment. " +
                "For each character infer a gender from context. " +
                "Never include the Narrator and never include narration as a character. " +
                "Respond with well-formed JSON: an object with a 'characters' array; each element has a " +
                "'character' (the name) and a 'gender' (one of male, female, unknown).";

        List<GptChatMessage> messages = new ArrayList<>();
        messages.add(new GptChatMessage("system", sweepPrompt));
        messages.add(new GptChatMessage("user", blockText));

        requestBody.setMessages(messages);
        requestBody.setReasoning_effort("low");
        requestBody.setMax_completion_tokens(4000);

        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiCompletionsEndpoint, gson.toJson(requestBody), responseListener);
    }

    public void adjudicateMergeCluster(String clusterData, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel("gpt-5.4");
        requestBody.setResponse_format(new GptResponseFormat(new MergeAdjudicationResponseSchema().getSchema()));

        String adjudicationPrompt =
                "You are a character-identity adjudication service for a novel. " +
                "You are given a CLUSTER of candidate character names that a string-similarity pre-filter " +
                "flagged as POSSIBLY referring to the same person (e.g. honorific/typo/inflection variants). " +
                "The pre-filter only NOMINATES; you decide. " +
                "Partition the candidate names into GROUPS, where every name inside a group refers to the SAME real person. " +
                "You MAY split the cluster into several groups, and you MAY place a name in its own singleton group when it is a distinct person. " +
                "NEVER merge two distinct people who merely share a surname or family name (fathers and sons, siblings, spouses, relatives are DIFFERENT people). " +
                "NEVER merge on a shared title alone. Only merge when the names plausibly denote one and the same individual. " +
                "When unsure, keep names SEPARATE (their own groups). " +
                "For each group: 'canonical_name' is the best display name for that person (prefer the fullest/most formal candidate that actually appears in the cluster); " +
                "'members' lists the cluster names that belong to that person, copied EXACTLY as given in the input (each input name appears in exactly one group); " +
                "'confidence' is 0..1 for how sure you are the members are the same person. " +
                "Use the sample lines only as evidence of who speaks. " +
                "Return well-formed JSON: a 'groups' array as specified. Every input name must appear in exactly one group.";

        List<GptChatMessage> messages = new ArrayList<>();
        messages.add(new GptChatMessage("system", adjudicationPrompt));

        String userPrompt = "[Candidate cluster]\n" + clusterData + "\n[Output]";
        messages.add(new GptChatMessage("user", userPrompt));

        requestBody.setMessages(messages);
        requestBody.setReasoning_effort("low");
        requestBody.setMax_completion_tokens(8000);

        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiCompletionsEndpoint, gson.toJson(requestBody), responseListener);
    }

    // Whole-cast consolidation: given the ENTIRE roster of character names extracted from a book,
    // group the ones that denote the same person (short-vs-full names, nicknames, titles) in ONE call,
    // using world knowledge rather than only string similarity. Reuses the merge-adjudication schema.
    public void consolidateCast(String castData, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel("gpt-5.4");
        requestBody.setResponse_format(new GptResponseFormat(new MergeAdjudicationResponseSchema().getSchema()));

        String consolidationPrompt =
                "You are a character-roster consolidation service for a novel. " +
                "You are given the ENTIRE list of character names extracted from a book; because each name was " +
                "captured from a different passage, the SAME character often appears under several surface forms. " +
                "Partition ALL the given names into GROUPS, where every name in a group refers to the SAME real person. " +
                "Merge names that denote one and the same individual, including: a short name vs. its fuller form " +
                "(e.g. 'Jaina' and 'Jaina Proudmoore'), nicknames and diminutives (e.g. 'Bob' and 'Robert'), and a " +
                "name with vs. without a title (e.g. 'Lady Jaina' and 'Jaina'). Use your knowledge of how names work, " +
                "not just spelling similarity. " +
                "NEVER merge two DISTINCT people who merely share a surname or family name (fathers and sons, siblings, " +
                "spouses and other relatives are DIFFERENT people). NEVER merge on a shared title alone. When unsure " +
                "whether two names are the same person, keep them in SEPARATE groups. " +
                "A name that is its own person goes in its own singleton group. " +
                "For each group: 'canonical_name' is the best display name (prefer the fullest/most formal name that " +
                "appears among the members); 'members' lists the input names in that group, copied EXACTLY as given " +
                "(each input name appears in exactly one group); 'confidence' is 0..1. " +
                "Use any sample lines only as supporting evidence. " +
                "Return well-formed JSON: a 'groups' array. Every input name must appear in exactly one group.";

        List<GptChatMessage> messages = new ArrayList<>();
        messages.add(new GptChatMessage("system", consolidationPrompt));
        messages.add(new GptChatMessage("user", "[Full character roster]\n" + castData + "\n[Output]"));

        requestBody.setMessages(messages);
        requestBody.setReasoning_effort("low");
        requestBody.setMax_completion_tokens(16000);

        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiCompletionsEndpoint, gson.toJson(requestBody), responseListener);
    }

    // Incremental cast growth: given the PREVIOUS chunk (context only), the CURRENT chunk, and the
    // cast discovered so far, return the COMPLETE updated cast (canonical_name + aliases + gender + age).
    // Reconciles surface forms across the chunk boundary and adds people first seen in the current chunk.
    public void updateCast(String previousChunk, String currentChunk, String currentRoster, String tag, ApiResponseListener responseListener)
    {
        GptChatRequest requestBody = new GptChatRequest();
        requestBody.setModel("gpt-5.4");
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

        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiCompletionsEndpoint, gson.toJson(requestBody), responseListener);
    }

    public void getSpeech(String input, String voice, String tag, ApiResponseListener responseListener)
    {
        GptTextToSpeechRequest requestBody = new GptTextToSpeechRequest("tts-1", input, voice, "mp3");
        Log.d("GptApiRepository", "tag: " + tag + "\nrequestBody:\n" + requestBody.toString());
        Gson gson = new Gson();
        enqueueRequest(openaiSpeechEndpoint, gson.toJson(requestBody), responseListener);
    }
    
    private void enqueueRequest(String endpoint, String jsonRequestBody, ApiResponseListener responseListener)
    {
        Request request = OkHttpSingleton.getInstance(appContext).createRequest(endpoint, jsonRequestBody, API_key);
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
