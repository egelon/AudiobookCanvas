package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Locale;

/**
 * {@link TtsRepository#toLocale}: the stored book language is normally the detector's
 * {@code xx_YY} code, but a project whose detection never ran keeps the creation default —
 * historically a BCP-47 tag ({@code en-US}) or a bare language ({@code en}). Splitting on
 * {@code _} and indexing [1] crashed TTS init on those.
 */
public class TtsLocaleParseTest
{
    @Test
    public void underscoreCode_parsesLanguageAndCountry()
    {
        assertEquals(new Locale("bg", "BG"), TtsRepository.toLocale("bg_BG"));
    }

    @Test
    public void bcp47HyphenTag_parsesLanguageAndCountry()
    {
        assertEquals(new Locale("en", "US"), TtsRepository.toLocale("en-US"));
    }

    @Test
    public void bareLanguage_parsesWithoutCountry()
    {
        assertEquals(new Locale("en"), TtsRepository.toLocale("en"));
    }
}
