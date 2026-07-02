package com.nimbusbg.audiobookcanvas.viewmodels;

import android.app.Activity;
import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import android.util.Log;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.listeners.BillingLaunchListener;
import com.nimbusbg.audiobookcanvas.data.listeners.BillingPricesListener;
import com.nimbusbg.audiobookcanvas.data.listeners.BillingSyncListener;
import com.nimbusbg.audiobookcanvas.data.local.AudiobookProjectDatabase;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;
import com.nimbusbg.audiobookcanvas.data.repository.AmbienceLibraryRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BillingRepository;
import com.nimbusbg.audiobookcanvas.data.repository.BundleRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class SoundBundlesViewModel extends AndroidViewModel
{
    private static final String TAG = "SoundBundlesViewModel";
    private static final String TIER_IAP = "IAP";

    private final BundleRepository bundleRepository;
    private final BillingRepository billingRepository;
    private final AmbienceLibraryRepository ambienceLibraryRepository;

    private final LiveData<List<SoundBundle>> bundles;

    /** Play Store price (formatted, e.g. "$2.99") keyed by sku, for purchasable bundles. */
    private final MutableLiveData<Map<String, String>> pricesBySku = new MutableLiveData<>();

    // One-shot user-facing message (billing errors, restore confirmation). The fragment
    // shows it and then calls consumeBillingMessage() so it doesn't re-fire on rotation.
    private final MutableLiveData<String> billingMessage = new MutableLiveData<>();

    public SoundBundlesViewModel(@NonNull Application application)
    {
        super(application);
        bundleRepository = new BundleRepository(application);
        billingRepository = new BillingRepository(application);
        ambienceLibraryRepository = new AmbienceLibraryRepository(application);
        bundles = bundleRepository.getAllBundlesLive();
        // The store can be opened before any audio generation ever ran, and seeding
        // otherwise only happens deep in the bake pipeline — without this a fresh
        // install shows an empty catalog. Idempotent, background-thread-only helper.
        AudiobookProjectDatabase.databaseWriteExecutor.execute(
                ambienceLibraryRepository::ensureSeeded);
    }

    public LiveData<List<SoundBundle>> getBundles()
    {
        return bundles;
    }

    public LiveData<Map<String, String>> getPricesBySku()
    {
        return pricesBySku;
    }

    public LiveData<String> getBillingMessage()
    {
        return billingMessage;
    }

    /** Clears the one-shot message after the fragment displayed it. Main thread only. */
    public void consumeBillingMessage()
    {
        billingMessage.setValue(null);
    }

    /**
     * Re-syncs Play entitlements into Room; the bundle list refreshes itself via LiveData.
     * Pass {@code notifyUser = true} for the explicit "Restore purchases" action: the user
     * gets a confirmation (or error) message and the sync is authoritative (may revoke
     * refunded bundles). The silent on-screen-open sync passes {@code false}: grant-only —
     * a stale Play cache must never revoke a just-completed purchase — and errors are
     * logged, not toasted (a device without Play services would otherwise pop an
     * unrequested billing error at every screen open and rotation).
     */
    public void refreshEntitlements(final boolean notifyUser)
    {
        billingRepository.refreshEntitlements(new BillingSyncListener()
        {
            @Override
            public void onEntitlementsSynced(Set<String> purchasedSkus)
            {
                if (notifyUser)
                {
                    billingMessage.postValue(
                            getApplication().getString(R.string.purchases_restored));
                }
            }

            @Override
            public void onBillingError(int responseCode, String debugMessage)
            {
                if (notifyUser)
                {
                    billingMessage.postValue(formatBillingError(responseCode, debugMessage));
                }
                else
                {
                    Log.w(TAG, "Silent entitlement sync failed: " + responseCode
                            + " " + debugMessage);
                }
            }
        }, /* authoritative = */ notifyUser);
    }

    /**
     * Fetches Play prices for every purchasable bundle (IAP tier with a non-null sku) in the
     * given list. Called by the fragment whenever the bundle list changes; an empty sku list
     * just yields an empty price map.
     */
    public void loadPrices(List<SoundBundle> bundleList)
    {
        List<String> skus = new ArrayList<>();
        if (bundleList != null)
        {
            for (SoundBundle bundle : bundleList)
            {
                if (TIER_IAP.equals(bundle.getTier()) && bundle.getSku() != null)
                {
                    skus.add(bundle.getSku());
                }
            }
        }
        billingRepository.queryPrices(skus, new BillingPricesListener()
        {
            @Override
            public void onPrices(Map<String, String> priceBySku)
            {
                pricesBySku.postValue(priceBySku);
            }

            @Override
            public void onBillingError(int responseCode, String debugMessage)
            {
                // Log-only, like the silent sync: loadPrices re-runs on every bundles
                // emission (screen open, rotation), so a toast here would nag users
                // without Play services on every recreation. The adapter already renders
                // the missing price as a disabled "Unavailable" button.
                Log.w(TAG, "Price query failed: " + responseCode + " " + debugMessage);
            }
        });
    }

    /**
     * Launches the Play purchase flow for a bundle. No-op for bundles without a sku or
     * already owned. On success Play's UI takes over and ownership lands in Room through the
     * billing repository, so there is nothing to do in onFlowLaunched.
     */
    public void buy(Activity activity, SoundBundle bundle)
    {
        if (bundle == null || bundle.getSku() == null || bundle.isOwned())
        {
            return;
        }
        billingRepository.launchPurchase(activity, bundle.getSku(), new BillingLaunchListener()
        {
            @Override
            public void onFlowLaunched()
            {
                // Play's purchase UI takes over; the bundle list updates via LiveData
                // once the entitlement is written to Room.
            }

            @Override
            public void onBillingError(int responseCode, String debugMessage)
            {
                billingMessage.postValue(formatBillingError(responseCode, debugMessage));
            }
        });
    }

    private String formatBillingError(int responseCode, String debugMessage)
    {
        String detail = (debugMessage == null || debugMessage.isEmpty())
                ? ("code " + responseCode)
                : (debugMessage + " (code " + responseCode + ")");
        return getApplication().getString(R.string.billing_error, detail);
    }
}
