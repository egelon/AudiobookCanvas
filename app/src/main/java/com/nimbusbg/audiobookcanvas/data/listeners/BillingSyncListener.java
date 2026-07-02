package com.nimbusbg.audiobookcanvas.data.listeners;

import java.util.Set;

/**
 * Result callback for {@code BillingRepository#refreshEntitlements}: the authoritative
 * set of currently-purchased skus reported by Google Play. By the time this fires, the
 * matching Room ownership updates have already been dispatched to the DB write executor —
 * the store UI observes the flips through {@code BundleRepository#getAllBundlesLive()},
 * so this callback is informational (e.g. hiding a "restoring purchases…" spinner).
 * May be invoked on the main thread or a billing worker thread.
 */
public interface BillingSyncListener {
    /** Full entitlement sync succeeded; {@code purchasedSkus} is Play's current truth. */
    void onEntitlementsSynced(Set<String> purchasedSkus);

    /**
     * The purchase query failed (offline, billing unavailable, …). Local ownership was
     * deliberately left untouched — never revoked on failure. {@code responseCode} is a
     * {@code BillingClient.BillingResponseCode}; {@code debugMessage} is Play's diagnostic.
     */
    void onBillingError(int responseCode, String debugMessage);
}
