package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JVM tests for {@link BillingRepository#ownershipChanges} — the grant/revoke diff
 * between Play's reported purchase set and the local {@code soundBundle} rows. The pinned
 * invariants: only {@code IAP}-tier rows with a real sku are billing-managed
 * ({@code FREE_BUILTIN} ownership belongs to seeding and is never flipped); incremental
 * purchase events ({@code revokeMissing == false}) may only grant; only the authoritative
 * full entitlement query ({@code revokeMissing == true}) may revoke.
 */
public class BillingRepositoryTest {

    private static SoundBundle bundle(String bundleId, String tier, String sku, boolean owned) {
        SoundBundle b = new SoundBundle(bundleId);
        b.setTier(tier);
        b.setSku(sku);
        b.setOwned(owned);
        return b;
    }

    private static Set<String> purchased(String... skus) {
        return new HashSet<>(Arrays.asList(skus));
    }

    @Test
    public void purchasedUnownedIapBundle_isGranted_inBothModes() {
        List<SoundBundle> bundles = Collections.singletonList(
                bundle("fantasy_pack", "IAP", "sku_fantasy", false));

        Map<String, Boolean> incremental = BillingRepository.ownershipChanges(
                bundles, purchased("sku_fantasy"), false);
        assertEquals(1, incremental.size());
        assertEquals(Boolean.TRUE, incremental.get("fantasy_pack"));

        Map<String, Boolean> full = BillingRepository.ownershipChanges(
                bundles, purchased("sku_fantasy"), true);
        assertEquals(1, full.size());
        assertEquals(Boolean.TRUE, full.get("fantasy_pack"));
    }

    @Test
    public void ownedIapBundleNoLongerPurchased_isRevokedOnlyByTheFullQuery() {
        // A FULL query is authoritative: an absent sku means refunded/revoked. An
        // INCREMENTAL PurchasesUpdated event only carries the just-changed purchases, so
        // absence there means nothing — it must never revoke.
        List<SoundBundle> bundles = Collections.singletonList(
                bundle("fantasy_pack", "IAP", "sku_fantasy", true));

        Map<String, Boolean> full = BillingRepository.ownershipChanges(
                bundles, purchased(), true);
        assertEquals(1, full.size());
        assertEquals(Boolean.FALSE, full.get("fantasy_pack"));

        Map<String, Boolean> incremental = BillingRepository.ownershipChanges(
                bundles, purchased(), false);
        assertTrue(incremental.isEmpty());
    }

    @Test
    public void freeBuiltinBundles_areNeverTouched() {
        // FREE_BUILTIN ownership comes from seeding, not billing — never flipped in
        // either direction, even when the row carries a sku-shaped value.
        List<SoundBundle> bundles = Arrays.asList(
                bundle("core", "FREE_BUILTIN", null, true),
                bundle("core_skued_owned", "FREE_BUILTIN", "sku_core", true),
                bundle("core_skued_unowned", "FREE_BUILTIN", "sku_extra", false));

        // Would grant core_skued_unowned / revoke core_skued_owned if the tier gate leaked.
        assertTrue(BillingRepository.ownershipChanges(
                bundles, purchased("sku_extra"), true).isEmpty());
        assertTrue(BillingRepository.ownershipChanges(
                bundles, purchased("sku_extra"), false).isEmpty());
        assertTrue(BillingRepository.ownershipChanges(
                bundles, purchased(), true).isEmpty());
    }

    @Test
    public void iapBundlesWithNullOrEmptySku_areNeverTouched() {
        // Grant direction: contains("") would match the empty sku if it participated.
        List<SoundBundle> unowned = Arrays.asList(
                bundle("no_sku", "IAP", null, false),
                bundle("empty_sku", "IAP", "", false));
        assertTrue(BillingRepository.ownershipChanges(unowned, purchased(""), true).isEmpty());
        assertTrue(BillingRepository.ownershipChanges(unowned, purchased(""), false).isEmpty());

        // Revoke direction: a full query with no purchases would revoke them if they
        // participated.
        List<SoundBundle> owned = Arrays.asList(
                bundle("no_sku", "IAP", null, true),
                bundle("empty_sku", "IAP", "", true));
        assertTrue(BillingRepository.ownershipChanges(owned, purchased(), true).isEmpty());
    }

    @Test
    public void rowsAlreadyInTheDesiredState_areOmitted() {
        List<SoundBundle> bundles = Arrays.asList(
                bundle("owned_and_purchased", "IAP", "sku_a", true),
                bundle("unowned_and_unpurchased", "IAP", "sku_b", false));

        assertTrue(BillingRepository.ownershipChanges(bundles, purchased("sku_a"), true).isEmpty());
        assertTrue(BillingRepository.ownershipChanges(bundles, purchased("sku_a"), false).isEmpty());
    }

    @Test
    public void fullQuery_grantsAndRevokesAcrossTheCatalogInOnePass() {
        List<SoundBundle> bundles = Arrays.asList(
                bundle("core", "FREE_BUILTIN", null, true),
                bundle("bought_now", "IAP", "sku_new", false),
                bundle("refunded", "IAP", "sku_old", true),
                bundle("still_owned", "IAP", "sku_kept", true));

        Map<String, Boolean> changes = BillingRepository.ownershipChanges(
                bundles, purchased("sku_new", "sku_kept"), true);
        assertEquals(2, changes.size());
        assertEquals(Boolean.TRUE, changes.get("bought_now"));
        assertEquals(Boolean.FALSE, changes.get("refunded"));
    }

    @Test
    public void nullInputs_yieldAnEmptyMap() {
        List<SoundBundle> bundles = Collections.singletonList(
                bundle("fantasy_pack", "IAP", "sku_fantasy", false));

        assertTrue(BillingRepository.ownershipChanges(null, purchased("sku_fantasy"), true).isEmpty());
        assertTrue(BillingRepository.ownershipChanges(bundles, null, true).isEmpty());
        assertTrue(BillingRepository.ownershipChanges(null, null, false).isEmpty());
    }
}
