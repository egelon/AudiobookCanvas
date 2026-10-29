package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Pure-JVM unit tests for {@link ApiKeyPreferences}: the HTTP-status → verdict mapping and
 * the key-bound validated state. The {@code Context}-backed getters delegate to
 * {@code PreferenceManager} and are not exercised here (same split as
 * {@code SoundscapePreferencesTest}).
 */
public class ApiKeyPreferencesTest {

    @Test
    public void classifyStatus_2xxIsValid() {
        assertEquals(ApiKeyPreferences.Verdict.VALID, ApiKeyPreferences.classifyStatus(200));
        assertEquals(ApiKeyPreferences.Verdict.VALID, ApiKeyPreferences.classifyStatus(204));
    }

    @Test
    public void classifyStatus_401IsInvalid() {
        assertEquals(ApiKeyPreferences.Verdict.INVALID, ApiKeyPreferences.classifyStatus(401));
    }

    @Test
    public void classifyStatus_transientOrOtherFailuresAreUnverified() {
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, ApiKeyPreferences.classifyStatus(429));
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, ApiKeyPreferences.classifyStatus(500));
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, ApiKeyPreferences.classifyStatus(503));
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, ApiKeyPreferences.classifyStatus(403));
        assertEquals(ApiKeyPreferences.Verdict.UNVERIFIED, ApiKeyPreferences.classifyStatus(302));
    }

    @Test
    public void hashKey_blankIsNull() {
        assertNull(ApiKeyPreferences.hashKey(null));
        assertNull(ApiKeyPreferences.hashKey(""));
        assertNull(ApiKeyPreferences.hashKey("   "));
    }

    @Test
    public void hashKey_isStableTrimmedAndNotTheKey() {
        String h = ApiKeyPreferences.hashKey("sk-test");
        assertEquals(64, h.length());
        assertEquals(h, ApiKeyPreferences.hashKey("  sk-test \n"));
        assertFalse(h.contains("sk-test"));
        assertNotEquals(h, ApiKeyPreferences.hashKey("sk-other"));
    }

    @Test
    public void isValidated_onlyForTheExactKeyThatPassed() {
        String stored = ApiKeyPreferences.hashKey("sk-good");
        assertTrue(ApiKeyPreferences.isValidated("sk-good", stored));
        assertFalse(ApiKeyPreferences.isValidated("sk-edited", stored));
    }

    @Test
    public void isValidated_falseWithoutStoredHashOrKey() {
        assertFalse(ApiKeyPreferences.isValidated("sk-good", null));
        assertFalse(ApiKeyPreferences.isValidated("", null));
        assertFalse(ApiKeyPreferences.isValidated(null, ApiKeyPreferences.hashKey("sk-good")));
    }
}
