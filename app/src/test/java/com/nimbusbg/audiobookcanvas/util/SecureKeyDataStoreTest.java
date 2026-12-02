package com.nimbusbg.audiobookcanvas.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.XmlResourceParser;

import androidx.fragment.app.FragmentActivity;
import androidx.preference.EditTextPreference;
import androidx.preference.PreferenceManager;
import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.util.LlmProviderPreferences.Provider;
import com.nimbusbg.audiobookcanvas.views.SettingsFragment;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.util.ArrayDeque;
import java.util.Deque;

/** Every API key goes through the vault: the data store, the readers, the Settings fields, the backup rules. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class SecureKeyDataStoreTest {

    private Context ctx;
    private SharedPreferences defaults;

    @Before
    public void setUp() {
        ctx = ApplicationProvider.getApplicationContext();
        SecureKeyStore.installCryptoForTest(new SecureKeyStoreTest.FakeCrypto());
        defaults = PreferenceManager.getDefaultSharedPreferences(ctx);
        defaults.edit().clear().commit();
        ctx.getSharedPreferences(SecureKeyStore.FILE, Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        SecureKeyStore.installCryptoForTest(null);
    }

    @Test
    public void putString_writesVaultNotDefaultPrefs() {
        new SecureKeyDataStore(ctx).putString("openai_API_key", "sk-x");
        assertEquals("sk-x", SecureKeyStore.get(ctx).read("openai_API_key"));
        assertFalse(defaults.contains("openai_API_key"));
        assertEquals("sk-x", new SecureKeyDataStore(ctx).getString("openai_API_key", "def"));
    }

    @Test
    public void apiKeyPreferences_readsVault() {
        SecureKeyStore.get(ctx).write("openai_API_key", "sk-y");
        assertEquals("sk-y", ApiKeyPreferences.getApiKey(ctx));
    }

    @Test
    public void llmProviderSetKey_writesVault() {
        LlmProviderPreferences.setKey(ctx, Provider.GEMINI, "g");
        assertEquals("g", SecureKeyStore.get(ctx).read("gemini_API_key"));
        assertEquals("g", LlmProviderPreferences.getKey(ctx, Provider.GEMINI));
        assertFalse(defaults.contains("gemini_API_key"));
    }

    @Test
    public void settingsField_showsStoredKey_andUnchangedOkKeepsIt() {
        SecureKeyStore.get(ctx).write("openai_API_key", "sk-z");

        ActivityController<FragmentActivity> controller = Robolectric.buildActivity(FragmentActivity.class);
        controller.get().setTheme(R.style.Theme_AudiobookCanvas);
        controller.setup();
        SettingsFragment fragment = new SettingsFragment();
        controller.get().getSupportFragmentManager().beginTransaction()
                .add(android.R.id.content, fragment).commitNow();

        EditTextPreference field = fragment.findPreference("openai_API_key");
        assertNotNull(field);
        assertEquals("sk-z", field.getText());

        assertTrue(field.callChangeListener("sk-z"));
        field.setText("sk-z");
        assertEquals("sk-z", SecureKeyStore.get(ctx).read("openai_API_key"));
        assertFalse(defaults.contains("openai_API_key"));
    }

    @Test
    public void backupRules_excludeVault() throws Exception {
        assertTrue(excludesVaultUnder(R.xml.backup_rules, "full-backup-content"));
        assertTrue(excludesVaultUnder(R.xml.data_extraction_rules, "cloud-backup"));
        assertTrue(excludesVaultUnder(R.xml.data_extraction_rules, "device-transfer"));
    }

    private boolean excludesVaultUnder(int xmlRes, String section) throws Exception {
        XmlResourceParser p = ctx.getResources().getXml(xmlRes);
        Deque<String> open = new ArrayDeque<>();
        boolean found = false;
        for (int e = p.getEventType(); e != XmlResourceParser.END_DOCUMENT; e = p.next()) {
            if (e == XmlResourceParser.START_TAG) {
                if ("exclude".equals(p.getName()) && section.equals(open.peek())
                        && "secure_keys.xml".equals(p.getAttributeValue(null, "path"))
                        && "sharedpref".equals(p.getAttributeValue(null, "domain"))) {
                    found = true;
                }
                open.push(p.getName());
            } else if (e == XmlResourceParser.END_TAG) {
                open.pop();
            }
        }
        p.close();
        return found;
    }
}
