package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import com.nimbusbg.audiobookcanvas.data.listeners.BillingLaunchListener;
import com.nimbusbg.audiobookcanvas.data.listeners.BillingPricesListener;
import com.nimbusbg.audiobookcanvas.data.listeners.BillingSyncListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.dao.SoundBundleDao;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Play Billing plumbing for the buy-forever sound-bundle packs: price lookup, purchase
 * launch, and entitlement sync into the {@code soundBundle} table.
 *
 * <p><b>No backend by design</b> (accepted plan decision): there is no server-side receipt
 * validation — entitlements are established client-side by querying Google Play through
 * {@link BillingClient}. Bundles are one-time INAPP products ("buy forever", no
 * subscriptions): an {@code IAP}-tier {@link SoundBundle} is owned exactly while Play
 * reports a {@code PURCHASED} purchase of its {@code sku}. {@code FREE_BUILTIN} bundles
 * are owned by seeding ({@link AmbienceLibraryRepository}) and are NEVER touched by
 * billing, in either direction. Ownership flips land in Room, so the store UI observes
 * purchase results through {@link BundleRepository#getAllBundlesLive()} — not through the
 * {@link BillingLaunchListener}, which only reports whether the purchase sheet opened.
 *
 * <p><b>Process-wide client:</b> Google requires at most one {@link BillingClient} per
 * process. Mirroring the {@code OkHttpSingleton}/{@code TtsSingleton} precedent (but kept
 * inside this class, like {@code AmbienceLibraryRepository}'s {@code SEED_LOCK}), the
 * client, connection state and pending-action queue are static, guarded by
 * {@link #CLIENT_LOCK}; every instance of this repository shares them. Calls made while
 * the client is still connecting are queued and drained when setup finishes — never
 * busy-waited, never blocked on.
 *
 * <p><b>Threading:</b> the library does not guarantee which thread delivers its callbacks,
 * so queued actions drained on setup-finished are re-posted to the main thread
 * ({@link #mainHandler()}); {@link #launchPurchase} must itself be called on the main
 * thread and never queues. All DB work hops to
 * {@link AudiobookProjectDatabase#databaseWriteExecutor}; the {@link BillingPricesListener}
 * / {@link BillingSyncListener} / {@link BillingLaunchListener} callbacks may be invoked
 * from either the main thread or a billing worker thread — ViewModels should publish
 * results with {@code LiveData.postValue}, per the app-wide convention.
 *
 * <p><b>Privacy:</b> purchase tokens are never logged — only product ids / bundle ids.
 */
public class BillingRepository {

    private static final String TAG = "BillingRepository";

    /**
     * Process-wide monitor guarding the shared client and its connection state (cf. the
     * {@code SEED_LOCK} precedent in {@link AmbienceLibraryRepository}).
     */
    private static final Object CLIENT_LOCK = new Object();

    /** The one BillingClient per process; lazily built on first use. Guarded by {@link #CLIENT_LOCK}. */
    private static BillingClient billingClient;
    /** Application context captured by the first constructed instance. Guarded by {@link #CLIENT_LOCK}. */
    private static Context appContext;
    /** True after {@code onBillingSetupFinished(OK)}, false again on disconnect. Guarded by {@link #CLIENT_LOCK}. */
    private static boolean connected;
    /** True while a {@code startConnection} is in flight (so it is issued only once). Guarded by {@link #CLIENT_LOCK}. */
    private static boolean connecting;
    /** Billing calls queued while the client connects; drained by the setup callback. Guarded by {@link #CLIENT_LOCK}. */
    private static final List<PendingAction> pendingActions = new ArrayList<>();
    /**
     * productId → details from the most recent {@link #queryPrices} — the details
     * {@link #launchPurchase} needs to build its flow params. Concurrent, not lock-guarded.
     */
    private static final Map<String, ProductDetails> productDetailsCache = new ConcurrentHashMap<>();

    /**
     * Queued actions drained on setup-finished are posted to the main thread — the library
     * does not guarantee which thread delivers its callbacks, and some drained actions
     * (a queued query re-issue) must behave like their original main-thread call sites.
     * LAZY on purpose: an eager {@code new Handler(Looper.getMainLooper())} in a static
     * initializer would blow up plain-JVM unit tests that load this class for the pure
     * {@link #ownershipChanges} helper (android.jar Looper is a stub off-device).
     * Guarded by {@link #CLIENT_LOCK}.
     */
    private static Handler mainHandler;

    /** The lazily-built main-thread handler (see {@link #mainHandler}). */
    private static Handler mainHandler() {
        synchronized (CLIENT_LOCK) {
            if (mainHandler == null) {
                mainHandler = new Handler(Looper.getMainLooper());
            }
            return mainHandler;
        }
    }

    /**
     * The process-wide purchase-result listener wired into the shared client. A result
     * here is INCREMENTAL — only the just-changed purchases — so it may only grant
     * ownership, never revoke (see {@link #handlePurchases}). The UI learns about the
     * outcome through the Room ownership flip, not through any launch listener.
     * {@code ITEM_ALREADY_OWNED} means the local table lags Play (owned elsewhere, or a
     * missed sync) — per Play guidance, re-query entitlements so the row heals instead of
     * leaving the Buy button a dead end.
     */
    private static final PurchasesUpdatedListener PURCHASES_UPDATED = (billingResult, purchases) -> {
        int code = billingResult.getResponseCode();
        if (code == BillingClient.BillingResponseCode.OK && purchases != null) {
            handlePurchases(purchases);
        } else if (code == BillingClient.BillingResponseCode.USER_CANCELED) {
            Log.i(TAG, "Purchase flow canceled by user");
        } else if (code == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            Log.i(TAG, "Purchase reports already-owned — re-syncing entitlements");
            syncEntitlements(null, /* authoritative = */ false);
        } else {
            Log.w(TAG, "Purchase update failed: " + code + " " + billingResult.getDebugMessage());
        }
    };

    /**
     * Connection lifecycle for the shared client: OK setup drains the pending-action
     * queue; failed setup fails every queued action through its error callback; a dropped
     * connection just flips the flags so the next billing call reconnects.
     */
    private static final BillingClientStateListener CONNECTION_LISTENER = new BillingClientStateListener() {
        @Override
        public void onBillingSetupFinished(BillingResult billingResult) {
            boolean ok = billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK;
            List<PendingAction> drained;
            synchronized (CLIENT_LOCK) {
                connecting = false;
                connected = ok;
                drained = new ArrayList<>(pendingActions);
                pendingActions.clear();
            }
            if (!ok) {
                Log.w(TAG, "Billing setup failed: " + billingResult.getResponseCode()
                        + " " + billingResult.getDebugMessage());
            }
            // Run/fail the drained actions OUTSIDE the lock (they issue billing calls and
            // invoke caller listeners, neither of which may run under CLIENT_LOCK) and ON
            // THE MAIN THREAD — the library does not guarantee this callback's thread.
            mainHandler().post(() -> {
                for (PendingAction pending : drained) {
                    if (ok) {
                        pending.action.run();
                    } else if (pending.onError != null) {
                        pending.onError.onError(billingResult.getResponseCode(),
                                billingResult.getDebugMessage());
                    }
                }
            });
        }

        @Override
        public void onBillingServiceDisconnected() {
            // Usually an established connection dropping — but it can also fire during a
            // connect handshake (service bound, then killed before setup-finished), in
            // which case actions ARE queued and would otherwise be stranded with no
            // terminal callback (the UI would wait forever). Fail them now; callers
            // surface the error and any retry reconnects.
            List<PendingAction> stranded;
            synchronized (CLIENT_LOCK) {
                connected = false;
                connecting = false;
                stranded = new ArrayList<>(pendingActions);
                pendingActions.clear();
            }
            Log.w(TAG, "Billing service disconnected — will reconnect on next billing call"
                    + (stranded.isEmpty() ? "" : ("; failing " + stranded.size()
                    + " queued action(s)")));
            if (!stranded.isEmpty()) {
                mainHandler().post(() -> {
                    for (PendingAction pending : stranded) {
                        if (pending.onError != null) {
                            pending.onError.onError(
                                    BillingClient.BillingResponseCode.SERVICE_DISCONNECTED,
                                    "Billing service disconnected");
                        }
                    }
                });
            }
        }
    };

    public BillingRepository(Application application) {
        synchronized (CLIENT_LOCK) {
            if (appContext == null) {
                appContext = application.getApplicationContext();
            }
        }
    }

    /**
     * Entitlement sync: query ALL current one-time purchases from Play, acknowledge what
     * needs acknowledging, and reconcile the {@code soundBundle} table.
     *
     * <p>{@code authoritative} decides whether the sync may REVOKE: automatic syncs (app
     * start, store-screen open) must pass {@code false} — grant + acknowledge only —
     * because Play's local purchase cache can momentarily lag a just-completed purchase,
     * and an authoritative reconcile against that stale snapshot would flip a bundle the
     * user just paid for back to unowned. Only the user's explicit "Restore purchases"
     * passes {@code true}, which additionally revokes owned bundles whose sku Play no
     * longer reports (refunds).
     *
     * <p>On query failure (offline, billing unavailable, …) ownership is deliberately left
     * untouched — never revoke on failure — and {@code listener.onBillingError} fires.
     *
     * @param listener optional (may be null); see {@link BillingSyncListener} for threading.
     */
    public void refreshEntitlements(BillingSyncListener listener, boolean authoritative) {
        syncEntitlements(listener, authoritative);
    }

    /**
     * Static core of {@link #refreshEntitlements} so the process-wide
     * {@link #PURCHASES_UPDATED} listener can trigger a heal-sync (e.g. on
     * {@code ITEM_ALREADY_OWNED}) without a repository instance.
     */
    private static void syncEntitlements(BillingSyncListener listener, boolean authoritative) {
        ensureConnected(() -> {
            QueryPurchasesParams params = QueryPurchasesParams.newBuilder()
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build();
            getClient().queryPurchasesAsync(params, (billingResult, purchases) -> {
                if (billingResult.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    Set<String> purchasedSkus = collectAndAcknowledgePurchased(purchases);
                    applyOwnership(purchasedSkus, /* revokeMissing = */ authoritative);
                    if (listener != null) {
                        listener.onEntitlementsSynced(purchasedSkus);
                    }
                } else {
                    Log.w(TAG, "Entitlement query failed: " + billingResult.getResponseCode()
                            + " " + billingResult.getDebugMessage());
                    if (listener != null) {
                        listener.onBillingError(billingResult.getResponseCode(),
                                billingResult.getDebugMessage());
                    }
                }
            });
        }, (responseCode, debugMessage) -> {
            if (listener != null) {
                listener.onBillingError(responseCode, debugMessage);
            }
        });
    }

    /**
     * Fetch localized store prices for the given one-time product skus and cache their
     * {@link ProductDetails} for a later {@link #launchPurchase}. A null/empty sku list
     * short-circuits to {@code onPrices(emptyMap)} without touching the connection.
     * Skus without one-time offer details are skipped (absent from the result map).
     */
    public void queryPrices(List<String> skus, BillingPricesListener listener) {
        if (skus == null || skus.isEmpty()) {
            listener.onPrices(Collections.emptyMap());
            return;
        }
        List<QueryProductDetailsParams.Product> products = new ArrayList<>();
        Set<String> seenSkus = new HashSet<>();
        for (String sku : skus) {
            if (sku == null || sku.isEmpty() || !seenSkus.add(sku)) {
                // Blank product ids make the params builder throw; duplicates are
                // rejected by Play — skip both instead of failing the whole query.
                continue;
            }
            products.add(QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(sku)
                    .setProductType(BillingClient.ProductType.INAPP)
                    .build());
        }
        if (products.isEmpty()) {
            listener.onPrices(Collections.emptyMap());
            return;
        }
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                .setProductList(products)
                .build();
        ensureConnected(() -> getClient().queryProductDetailsAsync(params, (billingResult, productDetailsList) -> {
            if (billingResult.getResponseCode() != BillingClient.BillingResponseCode.OK) {
                listener.onBillingError(billingResult.getResponseCode(),
                        billingResult.getDebugMessage());
                return;
            }
            Map<String, String> priceBySku = new HashMap<>();
            for (ProductDetails details : productDetailsList) {
                productDetailsCache.put(details.getProductId(), details);
                ProductDetails.OneTimePurchaseOfferDetails offer =
                        details.getOneTimePurchaseOfferDetails();
                if (offer != null) {
                    priceBySku.put(details.getProductId(), offer.getFormattedPrice());
                }
            }
            listener.onPrices(priceBySku);
        }), (responseCode, debugMessage) -> listener.onBillingError(responseCode, debugMessage));
    }

    /**
     * Launch the Play purchase sheet for {@code sku}. Must be called on the MAIN thread
     * (the store fragment's click handler) — {@code launchBillingFlow} starts Play's proxy
     * activity and is UI-thread-only. Requires a prior successful {@link #queryPrices}
     * covering this sku (that call populates the {@link ProductDetails} cache) — otherwise
     * fails fast with {@code DEVELOPER_ERROR}.
     *
     * <p>Unlike the query methods, a purchase launch is NEVER queued behind a pending
     * connection: queueing would capture the {@code activity} in a process-lifetime static
     * list (leak) and could pop the purchase sheet long after the user left the screen. If
     * the client is not connected the call fails fast with {@code SERVICE_DISCONNECTED}
     * and kicks off a reconnect so an immediate retry succeeds. The {@code activity} is
     * only used for the synchronous launch call — it is never stored.
     *
     * <p>{@code onFlowLaunched} only confirms the sheet opened; the purchase RESULT
     * arrives via the process-wide {@link #PURCHASES_UPDATED} listener and surfaces as a
     * Room ownership flip.
     */
    public void launchPurchase(Activity activity, String sku, BillingLaunchListener listener) {
        ProductDetails details = (sku == null) ? null : productDetailsCache.get(sku);
        if (details == null) {
            listener.onBillingError(BillingClient.BillingResponseCode.DEVELOPER_ERROR,
                    "Product details not loaded for " + sku);
            return;
        }
        boolean isConnected;
        synchronized (CLIENT_LOCK) {
            isConnected = connected;
        }
        if (!isConnected) {
            startConnectionIfNeeded();
            listener.onBillingError(BillingClient.BillingResponseCode.SERVICE_DISCONNECTED,
                    "Billing service is not connected yet — please try again");
            return;
        }
        BillingFlowParams params = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(Collections.singletonList(
                        BillingFlowParams.ProductDetailsParams.newBuilder()
                                .setProductDetails(details)
                                .build()))
                .build();
        BillingResult result = getClient().launchBillingFlow(activity, params);
        if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
            listener.onFlowLaunched();
        } else {
            listener.onBillingError(result.getResponseCode(), result.getDebugMessage());
        }
    }

    /**
     * Connect-then-run funnel used by every public method: lazily build the shared client,
     * run {@code action} immediately if connected, otherwise queue it (with its error
     * callback) and — if no connection attempt is already in flight — start one. Queued
     * actions are drained (or failed) by {@link #CONNECTION_LISTENER}. Never blocks.
     */
    private static void ensureConnected(Runnable action, ErrorCallback onError) {
        boolean runNow = false;
        BillingClient clientToStart = null;
        synchronized (CLIENT_LOCK) {
            ensureClientLocked();
            if (connected) {
                runNow = true;
            } else {
                pendingActions.add(new PendingAction(action, onError));
                if (!connecting) {
                    connecting = true;
                    clientToStart = billingClient;
                }
            }
        }
        // Both the action and startConnection run outside the lock.
        if (runNow) {
            action.run();
        } else if (clientToStart != null) {
            clientToStart.startConnection(CONNECTION_LISTENER);
        }
    }

    /**
     * Begin connecting (if not already connected/connecting) WITHOUT queueing anything —
     * used by {@link #launchPurchase} so a fast-failed purchase tap warms the connection
     * for the retry.
     */
    private static void startConnectionIfNeeded() {
        BillingClient clientToStart = null;
        synchronized (CLIENT_LOCK) {
            ensureClientLocked();
            if (!connected && !connecting) {
                connecting = true;
                clientToStart = billingClient;
            }
        }
        if (clientToStart != null) {
            clientToStart.startConnection(CONNECTION_LISTENER);
        }
    }

    /** Lazily build the shared client. Must be called under {@link #CLIENT_LOCK}. */
    private static void ensureClientLocked() {
        if (billingClient == null) {
            billingClient = BillingClient.newBuilder(appContext)
                    .setListener(PURCHASES_UPDATED)
                    .enablePendingPurchases(PendingPurchasesParams.newBuilder()
                            .enableOneTimeProducts()
                            .build())
                    .build();
        }
    }

    /** The shared client; non-null whenever an {@link #ensureConnected} action runs. */
    private static BillingClient getClient() {
        synchronized (CLIENT_LOCK) {
            return billingClient;
        }
    }

    /**
     * Grant ownership for an INCREMENTAL purchase update (the just-changed purchases from
     * {@link #PURCHASES_UPDATED}): collect the {@code PURCHASED} skus, acknowledge what
     * needs acknowledging, and apply grants only — an incremental event never revokes
     * (only the full query in {@link #refreshEntitlements} may). {@code PENDING} purchases
     * are ignored; they arrive here again once they complete.
     */
    private static void handlePurchases(List<Purchase> purchases) {
        Set<String> purchasedSkus = collectAndAcknowledgePurchased(purchases);
        applyOwnership(purchasedSkus, /* revokeMissing = */ false);
    }

    /**
     * The skus of every {@code PURCHASED} purchase in the list (a purchase can carry
     * several products), acknowledging unacknowledged ones as a side effect. Ownership is
     * granted regardless of the ack outcome: acknowledgement is Play's 3-day bookkeeping
     * requirement, not an entitlement gate. {@code PENDING} purchases are skipped — not
     * owned yet; they come back through {@link #PURCHASES_UPDATED} when they complete.
     */
    private static Set<String> collectAndAcknowledgePurchased(List<Purchase> purchases) {
        Set<String> purchasedSkus = new HashSet<>();
        if (purchases == null) {
            return purchasedSkus;
        }
        for (Purchase purchase : purchases) {
            if (purchase.getPurchaseState() != Purchase.PurchaseState.PURCHASED) {
                continue;
            }
            purchasedSkus.addAll(purchase.getProducts());
            if (!purchase.isAcknowledged()) {
                acknowledge(purchase);
            }
        }
        return purchasedSkus;
    }

    /** Fire-and-forget acknowledgement. Logs products only — never the purchase token. */
    private static void acknowledge(Purchase purchase) {
        BillingClient client;
        synchronized (CLIENT_LOCK) {
            client = billingClient;
        }
        if (client == null) {
            return; // purchases only ever arrive through the client, so this is theoretical
        }
        AcknowledgePurchaseParams params = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(purchase.getPurchaseToken())
                .build();
        client.acknowledgePurchase(params, result ->
                Log.i(TAG, "Acknowledged purchase of " + purchase.getProducts()
                        + ": response " + result.getResponseCode()));
    }

    /**
     * Reconcile the {@code soundBundle} table with {@code purchasedSkus} on the DB write
     * executor: load all rows, diff them via the pure {@link #ownershipChanges}, and write
     * the flips. {@code revokeMissing} distinguishes an authoritative FULL query (may
     * grant and revoke) from an incremental purchase event (grants only). Each flip is
     * logged by bundle id; purchase tokens never appear here.
     */
    private static void applyOwnership(Set<String> purchasedSkus, boolean revokeMissing) {
        Context context;
        synchronized (CLIENT_LOCK) {
            context = appContext;
        }
        if (context == null) {
            // Unreachable via the public API (the constructor captures the context before
            // any billing call can be made) — guarded anyway rather than crashing.
            Log.w(TAG, "applyOwnership before any BillingRepository was constructed — skipped");
            return;
        }
        AudiobookProjectDatabase.databaseWriteExecutor.execute(() -> {
            SoundBundleDao dao = AudiobookProjectDatabase.getInstance(context).soundBundleDao();
            List<SoundBundle> bundles = dao.getAll();
            Map<String, Boolean> changes = ownershipChanges(bundles, purchasedSkus, revokeMissing);
            for (Map.Entry<String, Boolean> change : changes.entrySet()) {
                // Targeted single-column UPDATE, not a whole-row write: the write executor
                // is an 8-thread pool, and update(row) would clobber columns a concurrent
                // writer (seeding, another sync) changed since our getAll() snapshot.
                dao.setOwned(change.getKey(), change.getValue());
                Log.i(TAG, "Bundle '" + change.getKey() + "' ownership -> "
                        + (change.getValue() ? "OWNED" : "NOT OWNED"));
            }
        });
    }

    /**
     * The pure ownership diff: which bundle rows must flip, given Play's purchased-sku set.
     * Returns bundleId → desired {@code owned} for rows that NEED changing; rows already
     * correct are omitted.
     *
     * <p>Rules: only rows with {@code tier == "IAP"} AND a non-null, non-empty sku
     * participate — {@code FREE_BUILTIN} and sku-less rows are never flipped in either
     * direction (their ownership belongs to seeding, not billing). Desired ownership is
     * {@code purchasedSkus.contains(sku)}. When {@code revokeMissing} is false (an
     * incremental purchase event) only grants are emitted; when true (an authoritative
     * full query) any mismatch is emitted, including revokes of refunded skus. Null
     * {@code bundles} or null {@code purchasedSkus} yield an empty map.
     *
     * <p>Pure and log-free; package-visible for JVM tests.
     */
    static Map<String, Boolean> ownershipChanges(List<SoundBundle> bundles,
                                                 Set<String> purchasedSkus,
                                                 boolean revokeMissing) {
        Map<String, Boolean> changes = new LinkedHashMap<>();
        if (bundles == null || purchasedSkus == null) {
            return changes;
        }
        for (SoundBundle bundle : bundles) {
            if (bundle == null || !"IAP".equals(bundle.getTier())) {
                continue; // FREE_BUILTIN (or unknown-tier) rows are never billing-managed
            }
            String sku = bundle.getSku();
            if (sku == null || sku.isEmpty()) {
                continue; // no store sku — not purchasable, so billing may not touch it
            }
            boolean desired = purchasedSkus.contains(sku);
            if (desired == bundle.isOwned()) {
                continue; // already correct
            }
            if (!desired && !revokeMissing) {
                continue; // incremental events may only GRANT, never revoke
            }
            changes.put(bundle.getBundleId(), desired);
        }
        return changes;
    }

    /** Internal error sink shared by the public listeners (they have no common parent). */
    private interface ErrorCallback {
        void onError(int responseCode, String debugMessage);
    }

    /** One billing call queued while the client connects: run on success, failed on setup error. */
    private static final class PendingAction {
        final Runnable action;
        final ErrorCallback onError;

        PendingAction(Runnable action, ErrorCallback onError) {
            this.action = action;
            this.onError = onError;
        }
    }
}
