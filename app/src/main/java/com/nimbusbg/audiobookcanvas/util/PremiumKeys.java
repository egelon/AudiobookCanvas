package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import com.nimbusbg.audiobookcanvas.R;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * The Soniox and ElevenLabs keys: where they live, whether the current one has been validated,
 * and whether automatic generation is paused for a provider.
 *
 * <p>The key itself is only ever in the {@link SecureKeyStore} vault. What this class keeps in the
 * default preferences reveals nothing about it: the SHA-256 of the key that passed validation
 * ({@code <keyName>_validated_hash}, the same rule as {@link ApiKeyPreferences}: a key counts as
 * ready only while {@code hash(currentKey) == storedHash}, so an edit re-locks automatically) and
 * the pause ({@code premium_paused_<provider>}, the reason in words as its value). A key is
 * trimmed everywhere, so a pasted trailing newline cannot make a validated key read as
 * unvalidated.</p>
 *
 * <p>It also remembers the books whose automatic scene audio a provider held back
 * ({@code premium_blocked_projects_<provider>}, comma-separated project ids): a book held back
 * before any of its jobs ran stores no scene error, so this list is the only way the resume after
 * a VALID verdict finds it again. A key change does not clear it; the resume takes it.</p>
 */
public final class PremiumKeys {

    public enum Provider { SONIOX, ELEVENLABS }

    private static final String VALIDATED_HASH_SUFFIX = "_validated_hash";
    private static final String PAUSED_PREFIX = "premium_paused_";
    private static final String BLOCKED_PREFIX = "premium_blocked_projects_";
    /** Guards every read-modify-write of the held-back lists (job threads, the DB executor, the resume thread). */
    private static final Object BLOCKED_LOCK = new Object();

    private PremiumKeys() {
    }

    /** The vault name of the provider's key (also the Settings preference key). */
    public static String keyName(Provider p) {
        switch (p) {
            case SONIOX:
                return "soniox_API_key";
            case ELEVENLABS:
            default:
                return "elevenlabs_API_key";
        }
    }

    /** The provider's key from the vault, trimmed; {@code ""} when unset or unreadable. */
    public static String getKey(Context ctx, Provider p) {
        return SecureKeyStore.get(ctx).read(keyName(p));
    }

    /**
     * Stores the key (trimmed; blank removes it). A key that differs from the stored one also
     * clears the validation and the pause: both belonged to the old key. When the write fails,
     * nothing changes.
     */
    public static void setKey(Context ctx, Provider p, @Nullable String key) {
        String trimmed = key == null ? "" : key.trim();
        boolean changed = !trimmed.equals(getKey(ctx, p));
        if (!SecureKeyStore.get(ctx).write(keyName(p), trimmed)) {
            return;
        }
        if (changed) {
            clearValidation(ctx, p);
            clearPause(ctx, p);
        }
    }

    /** The current key is non-empty and is exactly the one that passed validation. */
    public static boolean isReady(Context ctx, Provider p) {
        String key = getKey(ctx, p);
        if (key.isEmpty()) {
            return false;
        }
        String stored = prefs(ctx).getString(keyName(p) + VALIDATED_HASH_SUFFIX, null);
        return ApiKeyPreferences.isValidated(key, stored);
    }

    /** Records {@code key} as validated and ends the provider's pause. */
    public static void markValidated(Context ctx, Provider p, String key) {
        String hash = ApiKeyPreferences.hashKey(key);
        if (hash == null) {
            return;
        }
        prefs(ctx).edit()
                .putString(keyName(p) + VALIDATED_HASH_SUFFIX, hash)
                .remove(PAUSED_PREFIX + slug(p))
                .apply();
    }

    public static void clearValidation(Context ctx, Provider p) {
        prefs(ctx).edit().remove(keyName(p) + VALIDATED_HASH_SUFFIX).apply();
    }

    /** Pauses automatic generation for the provider; {@code reasonWords} is shown to the user. */
    public static void setPaused(Context ctx, Provider p, String reasonWords) {
        prefs(ctx).edit().putString(PAUSED_PREFIX + slug(p), reasonWords).apply();
    }

    /** Why the provider is paused, or null when it is not. */
    @Nullable
    public static String pausedReason(Context ctx, Provider p) {
        return prefs(ctx).getString(PAUSED_PREFIX + slug(p), null);
    }

    public static void clearPause(Context ctx, Provider p) {
        prefs(ctx).edit().remove(PAUSED_PREFIX + slug(p)).apply();
    }

    /** Whether a default-preferences key is a provider's pause (for change listeners). */
    public static boolean isPauseKey(@Nullable String prefKey) {
        return prefKey != null && prefKey.startsWith(PAUSED_PREFIX);
    }

    public static Set<Provider> pausedProviders(Context ctx) {
        Set<Provider> paused = EnumSet.noneOf(Provider.class);
        for (Provider p : Provider.values()) {
            if (pausedReason(ctx, p) != null) {
                paused.add(p);
            }
        }
        return paused;
    }

    /**
     * Remembers that the automatic path held the book's scene audio back for {@code p} (paused, or
     * no validated key). Any thread.
     */
    public static void addBlockedProject(Context ctx, Provider p, int projectId) {
        synchronized (BLOCKED_LOCK) {
            Set<Integer> ids = blockedProjects(ctx, p);
            if (ids.add(projectId)) {
                writeBlocked(ctx, p, ids);
            }
        }
    }

    /** The books held back for {@code p}, in id order; empty when none. Any thread. */
    public static Set<Integer> blockedProjects(Context ctx, Provider p) {
        Set<Integer> ids = new TreeSet<>();
        String stored;
        synchronized (BLOCKED_LOCK) {
            stored = prefs(ctx).getString(BLOCKED_PREFIX + slug(p), null);
        }
        if (stored == null) {
            return ids;
        }
        for (String part : stored.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                ids.add(Integer.parseInt(trimmed));
            } catch (NumberFormatException ignored) {
                // Not an id: skipped.
            }
        }
        return ids;
    }

    /**
     * The books held back for {@code p}, and the list cleared, in one step: a book held back again
     * right after (another provider still blocks it) is recorded anew, never wiped. Any thread.
     */
    public static Set<Integer> takeBlockedProjects(Context ctx, Provider p) {
        synchronized (BLOCKED_LOCK) {
            Set<Integer> ids = blockedProjects(ctx, p);
            if (!ids.isEmpty()) {
                prefs(ctx).edit().remove(BLOCKED_PREFIX + slug(p)).commit();
            }
            return ids;
        }
    }

    private static void writeBlocked(Context ctx, Provider p, Set<Integer> ids) {
        StringBuilder joined = new StringBuilder();
        for (Integer id : ids) {
            if (joined.length() > 0) {
                joined.append(',');
            }
            joined.append(id);
        }
        prefs(ctx).edit().putString(BLOCKED_PREFIX + slug(p), joined.toString()).commit();
    }

    /** The provider's name as the user reads it. */
    public static String displayName(Context ctx, Provider p) {
        switch (p) {
            case SONIOX:
                return ctx.getString(R.string.premium_provider_soniox);
            case ELEVENLABS:
            default:
                return ctx.getString(R.string.premium_provider_elevenlabs);
        }
    }

    private static String slug(Provider p) {
        return p.name().toLowerCase(Locale.ROOT);
    }

    private static SharedPreferences prefs(Context ctx) {
        return PreferenceManager.getDefaultSharedPreferences(ctx);
    }
}
