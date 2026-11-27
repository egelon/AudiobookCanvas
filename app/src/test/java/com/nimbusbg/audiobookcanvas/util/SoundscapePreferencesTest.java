package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Unit tests for {@link SoundscapePreferences}: the DEFAULT constants, the pure {@link
 * SoundscapePreferences#clampVolume(int)} (volumes 0..100), and the sound-source choice read
 * from the default shared preferences (Robolectric supplies them; each test starts empty).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SoundscapePreferencesTest {

    private static Context storeSoundSource(String value) {
        Context ctx = ApplicationProvider.getApplicationContext();
        PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putString(SoundscapePreferences.KEY_SOUND_SOURCE, value).commit();
        return ctx;
    }

    @Test
    public void soundSource_keysAndValuesMatchTheXml() {
        assertEquals("sound_source", SoundscapePreferences.KEY_SOUND_SOURCE);
        assertEquals("packs", SoundscapePreferences.SOURCE_PACKS);
        assertEquals("generate", SoundscapePreferences.SOURCE_GENERATE);
        assertEquals(SoundscapePreferences.SOURCE_PACKS, SoundscapePreferences.DEFAULT_SOUND_SOURCE);
    }

    @Test
    public void soundSource_defaultsToPacks() {
        assertFalse(SoundscapePreferences.prefersGeneration(ApplicationProvider.getApplicationContext()));
    }

    @Test
    public void soundSource_generateIsPreferredOnceStored() {
        assertTrue(SoundscapePreferences.prefersGeneration(storeSoundSource("generate")));
    }

    @Test
    public void soundSource_packsStoredMeansPacks() {
        assertFalse(SoundscapePreferences.prefersGeneration(storeSoundSource("packs")));
    }

    @Test
    public void soundSource_unknownStoredValueMeansPacks() {
        assertFalse(SoundscapePreferences.prefersGeneration(storeSoundSource("cloud")));
        assertFalse(SoundscapePreferences.prefersGeneration(storeSoundSource("")));
    }

    @Test
    public void defaults_matchTheXmlDefaults() {
        assertTrue(SoundscapePreferences.DEFAULT_SOUNDSCAPE_ENABLED);
        assertTrue(SoundscapePreferences.DEFAULT_ONESHOTS_ENABLED);
        assertEquals(15, SoundscapePreferences.DEFAULT_BED_VOLUME);
        assertEquals(25, SoundscapePreferences.DEFAULT_ONESHOT_VOLUME);
    }

    @Test
    public void clampVolume_passesThroughInRange() {
        assertEquals(0, SoundscapePreferences.clampVolume(0));
        assertEquals(15, SoundscapePreferences.clampVolume(15));
        assertEquals(50, SoundscapePreferences.clampVolume(50));
        assertEquals(100, SoundscapePreferences.clampVolume(100));
    }

    @Test
    public void clampVolume_clampsBelowZeroToZero() {
        assertEquals(0, SoundscapePreferences.clampVolume(-1));
        assertEquals(0, SoundscapePreferences.clampVolume(-1000));
    }

    @Test
    public void clampVolume_clampsAboveHundredToHundred() {
        assertEquals(100, SoundscapePreferences.clampVolume(101));
        assertEquals(100, SoundscapePreferences.clampVolume(9999));
    }

    @Test
    public void volumeBounds_areZeroToHundred() {
        assertEquals(0, SoundscapePreferences.MIN_VOLUME);
        assertEquals(100, SoundscapePreferences.MAX_VOLUME);
    }
}
