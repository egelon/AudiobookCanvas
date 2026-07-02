package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.SoundBundle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SoundBundlesAdapter extends RecyclerView.Adapter<SoundBundlesAdapter.BundleHolder>
{
    private static final String TIER_IAP = "IAP";

    public interface BuyClickListener
    {
        void onBuyClicked(SoundBundle bundle);
    }

    private List<SoundBundle> bundles = new ArrayList<>();
    // Play Store price keyed by sku; empty until the billing query answers (or when
    // billing is unavailable, in which case Buy renders as a disabled "Unavailable").
    private Map<String, String> priceBySku = new HashMap<>();
    private BuyClickListener buyClickListener;

    public void setBuyClickListener(BuyClickListener listener)
    {
        this.buyClickListener = listener;
    }

    public void setBundles(List<SoundBundle> newBundles)
    {
        this.bundles = (newBundles != null) ? newBundles : new ArrayList<SoundBundle>();
        notifyDataSetChanged();
    }

    public void setPrices(Map<String, String> newPrices)
    {
        this.priceBySku = (newPrices != null) ? newPrices : new HashMap<String, String>();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public BundleHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.sound_bundle_item, parent, false);
        return new BundleHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull BundleHolder holder, int position)
    {
        SoundBundle bundle = bundles.get(position);
        Context context = holder.itemView.getContext();

        String displayName = bundle.getDisplayName();
        holder.title.setText((displayName != null) ? displayName : bundle.getBundleId());

        String genre = bundle.getGenre();
        if (genre == null || genre.isEmpty())
        {
            holder.genre.setVisibility(View.GONE);
        }
        else
        {
            holder.genre.setVisibility(View.VISIBLE);
            holder.genre.setText(genre);
        }

        if (!TIER_IAP.equals(bundle.getTier()))
        {
            // Built-in pack: always available, nothing to buy.
            holder.status.setVisibility(View.VISIBLE);
            holder.status.setText(R.string.bundle_status_included);
            holder.buyButton.setVisibility(View.GONE);
        }
        else if (bundle.isOwned())
        {
            holder.status.setVisibility(View.VISIBLE);
            holder.status.setText(R.string.bundle_status_owned);
            holder.buyButton.setVisibility(View.GONE);
        }
        else
        {
            holder.status.setVisibility(View.GONE);
            holder.buyButton.setVisibility(View.VISIBLE);
            String price = (bundle.getSku() != null) ? priceBySku.get(bundle.getSku()) : null;
            if (price != null)
            {
                holder.buyButton.setEnabled(true);
                holder.buyButton.setText(context.getString(R.string.bundle_buy_with_price, price));
            }
            else
            {
                // No price yet (query pending) or billing unavailable.
                holder.buyButton.setEnabled(false);
                holder.buyButton.setText(R.string.bundle_unavailable);
            }
        }
    }

    @Override
    public int getItemCount()
    {
        return bundles.size();
    }

    class BundleHolder extends RecyclerView.ViewHolder
    {
        private final TextView title;
        private final TextView genre;
        private final TextView status;
        private final MaterialButton buyButton;

        BundleHolder(@NonNull View itemView)
        {
            super(itemView);
            title = itemView.findViewById(R.id.bundle_item_title);
            genre = itemView.findViewById(R.id.bundle_item_genre);
            status = itemView.findViewById(R.id.bundle_item_status);
            buyButton = itemView.findViewById(R.id.bundle_item_buy_btn);

            buyButton.setOnClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) { return; }
                if (buyClickListener != null)
                {
                    buyClickListener.onBuyClicked(bundles.get(pos));
                }
            });
        }
    }
}
