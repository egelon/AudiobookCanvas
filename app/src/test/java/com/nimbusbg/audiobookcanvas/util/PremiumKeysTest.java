package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.EnumSet;

/** The premium providers' keys: vault storage, the validated hash, and the stored pause. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class PremiumKeysTest {

    private static final PremiumKeys.Provider SNX = PremiumKeys.Provider.SONIOX;
    private static final PremiumKeys.Provider EL = PremiumKeys.Provider.ELEVENLABS;

    private Context ctx;

    @Before
    public void setUp() {
        ctx = ApplicationProvider.getApplicationContext();
        SecureKeyStore.installCryptoForTest(new SecureKeyStoreTest.FakeCrypto());
        PreferenceManager.getDefaultSharedPreferences(ctx).edit().clear().commit();
        ctx.getSharedPreferences(SecureKeyStore.FILE, Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        SecureKeyStore.installCryptoForTest(null);
    }

    @Test
    public void keyNames_matchTheVaultNames() {
        assertEquals("soniox_API_key", PremiumKeys.keyName(SNX));
        assertEquals("elevenlabs_API_key", PremiumKeys.keyName(EL));
    }

    @Test
    public void setKey_storesInVault_notDefaultPrefs() {
        PremiumKeys.setKey(ctx, SNX, "  sk-test \n");
        assertEquals("sk-test", PremiumKeys.getKey(ctx, SNX));
        assertEquals("sk-test", SecureKeyStore.get(ctx).read("soniox_API_key"));
        assertFalse(PreferenceManager.getDefaultSharedPreferences(ctx).contains("soniox_API_key"));
    }

    @Test
    public void setKey_clearsValidationAndPause() {
        PremiumKeys.setKey(ctx, EL, "a");
        PremiumKeys.markValidated(ctx, EL, "a");
        PremiumKeys.setPaused(ctx, EL, "out of credits");
        assertTrue(PremiumKeys.isReady(ctx, EL));

        PremiumKeys.setKey(ctx, EL, "b");

        assertFalse(PremiumKeys.isReady(ctx, EL));
        assertNull(PremiumKeys.pausedReason(ctx, EL));
    }

    @Test
    public void markValidated_thenIsReady() {
        PremiumKeys.setKey(ctx, SNX, "k");
        assertFalse(PremiumKeys.isReady(ctx, SNX));
        PremiumKeys.markValidated(ctx, SNX, "k");
        assertTrue(PremiumKeys.isReady(ctx, SNX));
    }

    @Test
    public void markValidated_clearsPause() {
        PremiumKeys.setKey(ctx, SNX, "k");
        PremiumKeys.setPaused(ctx, SNX, "key rejected");
        PremiumKeys.markValidated(ctx, SNX, "k");
        assertNull(PremiumKeys.pausedReason(ctx, SNX));
    }

    @Test
    public void markValidated_isPerProvider() {
        PremiumKeys.setKey(ctx, SNX, "k");
        PremiumKeys.setKey(ctx, EL, "k");
        PremiumKeys.markValidated(ctx, SNX, "k");
        assertTrue(PremiumKeys.isReady(ctx, SNX));
        assertFalse(PremiumKeys.isReady(ctx, EL));
    }

    @Test
    public void editedKey_notReady() {
        PremiumKeys.setKey(ctx, SNX, "k");
        PremiumKeys.markValidated(ctx, SNX, "k");
        // A key written straight to the vault (e.g. the Settings field) is not the validated one.
        SecureKeyStore.get(ctx).write("soniox_API_key", "other");
        assertFalse(PremiumKeys.isReady(ctx, SNX));
    }

    @Test
    public void trailingWhitespaceKey_stillReady() {
        PremiumKeys.setKey(ctx, SNX, " k \n");
        PremiumKeys.markValidated(ctx, SNX, " k \n");
        assertTrue(PremiumKeys.isReady(ctx, SNX));
    }

    @Test
    public void noKey_notReady() {
        PremiumKeys.markValidated(ctx, SNX, "k");
        assertFalse(PremiumKeys.isReady(ctx, SNX));
    }

    @Test
    public void clearValidation_makesNotReady() {
        PremiumKeys.setKey(ctx, SNX, "k");
        PremiumKeys.markValidated(ctx, SNX, "k");
        PremiumKeys.clearValidation(ctx, SNX);
        assertFalse(PremiumKeys.isReady(ctx, SNX));
    }

    @Test
    public void pausedProviders_listsOnlyPaused() {
        assertEquals(Collections.emptySet(), PremiumKeys.pausedProviders(ctx));
        PremiumKeys.setPaused(ctx, EL, "out of credits");
        assertEquals(EnumSet.of(EL), PremiumKeys.pausedProviders(ctx));
        assertEquals("out of credits", PremiumKeys.pausedReason(ctx, EL));
        assertNull(PremiumKeys.pausedReason(ctx, SNX));
        PremiumKeys.clearPause(ctx, EL);
        assertEquals(Collections.emptySet(), PremiumKeys.pausedProviders(ctx));
    }

    @Test
    public void pause_storedUnderTheDocumentedPreference() {
        PremiumKeys.setPaused(ctx, EL, "words");
        assertEquals("words", PreferenceManager.getDefaultSharedPreferences(ctx)
                .getString("premium_paused_elevenlabs", null));
    }

    @Test
    public void displayName_readsStringResources() {
        assertEquals("Soniox", PremiumKeys.displayName(ctx, SNX));
        assertEquals("ElevenLabs", PremiumKeys.displayName(ctx, EL));
    }
}
