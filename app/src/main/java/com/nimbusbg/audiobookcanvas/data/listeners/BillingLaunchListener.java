package com.nimbusbg.audiobookcanvas.data.listeners;

/**
 * Result callback for {@code BillingRepository#launchPurchase}. {@code onFlowLaunched}
 * only means the Play purchase sheet opened — the purchase RESULT does not come through
 * this listener: it arrives via the process-wide {@code PurchasesUpdatedListener} and
 * lands as a Room ownership flip observable through
 * {@code BundleRepository#getAllBundlesLive()}. May be invoked on the main thread or a
 * billing worker thread.
 */
public interface BillingLaunchListener {
    /** The Play billing flow (purchase sheet) was launched successfully. */
    void onFlowLaunched();

    /**
     * The flow could not be launched (e.g. product details not loaded yet, or Play
     * rejected the launch). {@code responseCode} is a
     * {@code BillingClient.BillingResponseCode}; {@code debugMessage} is the diagnostic.
     */
    void onBillingError(int responseCode, String debugMessage);
}
