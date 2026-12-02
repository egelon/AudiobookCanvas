package com.nimbusbg.audiobookcanvas.util;

/**
 * Lets a test outside the util package put the key vault on a software AES-GCM key, as the util
 * tests do ({@code SecureKeyStore.Crypto} is package-private). Call {@link #install()} in setUp
 * and {@link #uninstall()} in tearDown.
 */
public final class VaultTestSupport {

    private VaultTestSupport() {
    }

    public static void install() {
        SecureKeyStore.installCryptoForTest(new SecureKeyStoreTest.FakeCrypto());
    }

    public static void uninstall() {
        SecureKeyStore.installCryptoForTest(null);
    }
}
