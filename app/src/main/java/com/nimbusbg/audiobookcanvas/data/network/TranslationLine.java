package com.nimbusbg.audiobookcanvas.data.network;

/**
 * One input line of the per-scene translation call
 * ({@code GptApiRepository.translateScene}): serialized by Gson into the
 * {@code {id, speaker, text}} objects of the request's {@code [Lines]} JSON
 * array. {@code id} is the caller's stable line id (echoed back by the model
 * in {@code translations[].id}), {@code speaker} is a read-only label the
 * model must NOT translate, {@code text} is the line to translate.
 */
public class TranslationLine
{
    private final int id;
    private final String speaker;
    private final String text;

    public TranslationLine(int id, String speaker, String text)
    {
        this.id = id;
        this.speaker = speaker;
        this.text = text;
    }

    public int getId()
    {
        return id;
    }

    public String getSpeaker()
    {
        return speaker;
    }

    public String getText()
    {
        return text;
    }
}
