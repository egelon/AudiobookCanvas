package com.nimbusbg.audiobookcanvas.data.local.entities;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.PrimaryKey;

import java.io.Serializable;

/**
 * A purchasable / installable pack of soundscape assets (a "sound bundle"). The
 * built-in CC0 pack ships as {@code tier = FREE_BUILTIN}; premium packs carry a
 * store {@code sku} and are gated on {@code owned}/{@code installed}.
 *
 * Room uses the single-arg constructor for the {@code bundle_id} primary key and
 * the setters for the remaining columns. Non-value defaults ({@code owned},
 * {@code installed}) rely on {@code defaultValue}; value defaults ({@code tier},
 * {@code version}) are also carried as field initializers.
 */
@Entity(tableName = "soundBundle")
public class SoundBundle implements Serializable {

    @NonNull
    @PrimaryKey
    @ColumnInfo(name = "bundle_id")
    private String bundleId;

    @ColumnInfo(name = "display_name")
    private String displayName;

    @ColumnInfo(name = "genre")
    private String genre;

    @NonNull
    @ColumnInfo(name = "tier", defaultValue = "FREE_BUILTIN")
    private String tier = "FREE_BUILTIN";

    @ColumnInfo(name = "sku")
    private String sku;

    @ColumnInfo(name = "version", defaultValue = "1")
    private int version = 1;

    @ColumnInfo(name = "owned", defaultValue = "0")
    private boolean owned;

    @ColumnInfo(name = "installed", defaultValue = "0")
    private boolean installed;

    public SoundBundle(@NonNull String bundleId) {
        this.bundleId = bundleId;
    }

    @NonNull
    public String getBundleId() {
        return bundleId;
    }

    public void setBundleId(@NonNull String bundleId) {
        this.bundleId = bundleId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getGenre() {
        return genre;
    }

    public void setGenre(String genre) {
        this.genre = genre;
    }

    @NonNull
    public String getTier() {
        return tier;
    }

    public void setTier(@NonNull String tier) {
        this.tier = tier;
    }

    public String getSku() {
        return sku;
    }

    public void setSku(String sku) {
        this.sku = sku;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public boolean isOwned() {
        return owned;
    }

    public void setOwned(boolean owned) {
        this.owned = owned;
    }

    public boolean isInstalled() {
        return installed;
    }

    public void setInstalled(boolean installed) {
        this.installed = installed;
    }
}
