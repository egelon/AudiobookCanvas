package com.nimbusbg.audiobookcanvas.data.extraction;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;

/**
 * Does a chain request fit a model's context window? Asked BEFORE the request is sent, for a model that
 * has a window the chain must plan for ({@link LlmClient#contextTokens}): the on-device model reads about
 * 33 prompt tokens a second, so a request that cannot fit costs minutes before it fails (finding F9: a
 * sound request of 15,027 tokens in a 16,384 window, 874 s, reply cut at {@code context_full}).
 *
 * <p>The count is an ESTIMATE: the app's own token count (cl100k, as the chunker counts a chunk), not
 * the model's tokenizer. Measured against Gemma 4 E4B on 165 lab requests of all six passes, the model's
 * count is 0.997 to 1.031 times this one, chat template included; on the phone 1.04 to 1.05 (English).
 * {@link #PROMPT_MARGIN} and {@link #TEMPLATE_TOKENS} stand above that. Pure Java, no Android types.</p>
 */
public final class ChainBudget
{
    /** The model's prompt tokens per estimated token, with room above the measured 1.05. */
    static final double PROMPT_MARGIN = 1.10;
    /** The chat template around the two messages. */
    static final int TEMPLATE_TOKENS = 64;
    /**
     * Reply room one scene of the sound pass needs. Measured on Gemma 4 E4B (lab, sound v5, 30 replies):
     * 177 tokens a scene on average, 224 at most.
     */
    public static final int SOUND_REPLY_TOKENS_PER_SCENE = 260;

    private static Encoding encoding;
    private static boolean encodingTried;

    private ChainBudget() { }

    private static synchronized Encoding encoding()
    {
        if (!encodingTried)
        {
            encodingTried = true;
            try
            {
                // Lazy registry: cl100k only. Loaded on the first estimate, so never for a cloud provider.
                encoding = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.CL100K_BASE);
            }
            catch (Throwable t)
            {
                encoding = null;
            }
        }
        return encoding;
    }

    /** The app's token count of {@code text} (cl100k); about 3 characters a token when it cannot be counted. */
    public static int estimateTokens(String text)
    {
        if (text == null || text.isEmpty()) { return 0; }
        Encoding enc = encoding();
        if (enc != null)
        {
            try
            {
                return enc.countTokens(text);
            }
            catch (Throwable t)
            {
                // fall through to the character estimate
            }
        }
        return (int) Math.ceil(text.length() / 3.0);
    }

    /** Prompt tokens to plan for: both messages, the margin and the chat template. */
    public static int promptTokens(String system, String user)
    {
        return (int) Math.ceil((estimateTokens(system) + estimateTokens(user)) * PROMPT_MARGIN) + TEMPLATE_TOKENS;
    }

    /** Tokens to plan for a sound request that asks {@code scenes} scenes: the prompt plus the reply. */
    public static int soundRequestTokens(String system, String user, int scenes)
    {
        return promptTokens(system, user) + scenes * SOUND_REPLY_TOKENS_PER_SCENE;
    }

    /** A window of 0 (or less) is "no window to plan for": everything fits. */
    public static boolean fits(int requestTokens, int contextTokens)
    {
        return contextTokens <= 0 || requestTokens <= contextTokens;
    }
}
