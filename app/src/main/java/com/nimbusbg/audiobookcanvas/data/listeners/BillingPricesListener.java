package com.nimbusbg.audiobookcanvas.data.listeners;

import java.util.Map;

/**
 * Result callback for {@code BillingRepository#queryPrices}: localized, store-formatted
 * prices for one-time sound-bundle products, keyed by product id (sku). Exactly one of the
 * two methods fires per query. May be invoked on the main thread or a billing worker
 * thread — publish to the UI with {@code LiveData.postValue}.
 */
public interface BillingPricesListener {
    /**
     * Formatted localized price (e.g. "€2.99") per queried sku. Skus Play did not return
     * (unknown product id, or no one-time offer) are simply absent from the map.
     */
    void onPrices(Map<String, String> priceBySku);

    /**
     * The price query failed. {@code responseCode} is a
     * {@code BillingClient.BillingResponseCode}; {@code debugMessage} is Play's diagnostic.
     */
    void onBillingError(int responseCode, String debugMessage);
}
