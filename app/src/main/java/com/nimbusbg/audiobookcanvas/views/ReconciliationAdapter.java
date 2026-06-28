package com.nimbusbg.audiobookcanvas.views;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.materialswitch.MaterialSwitch;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.model.ProposedMerge;

import android.text.TextUtils;

import java.util.ArrayList;
import java.util.List;

public class ReconciliationAdapter extends RecyclerView.Adapter<ReconciliationAdapter.MergeHolder>
{
    private List<ProposedMerge> merges = new ArrayList<>();

    public void setMerges(List<ProposedMerge> merges)
    {
        this.merges = (merges == null) ? new ArrayList<>() : merges;
        notifyDataSetChanged();
    }

    /** Returns only the proposals the user left toggled ON. */
    public List<ProposedMerge> getApprovedMerges()
    {
        List<ProposedMerge> approved = new ArrayList<>();
        for (ProposedMerge m : merges)
        {
            if (m.approved) { approved.add(m); }
        }
        return approved;
    }

    @NonNull
    @Override
    public MergeHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.reconciliation_item, parent, false);
        return new MergeHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull MergeHolder holder, int position)
    {
        ProposedMerge merge = merges.get(position);
        holder.survivor.setText(merge.survivorName);
        holder.members.setText(TextUtils.join(", ", merge.displayMembers));
        holder.confidence.setText(String.format(java.util.Locale.getDefault(),
                "%d%% match", merge.similarityPercent));
        holder.toggle.setOnCheckedChangeListener(null);
        holder.toggle.setChecked(merge.approved);
        holder.toggle.setOnCheckedChangeListener((b, checked) -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) { merges.get(pos).approved = checked; }
        });
    }

    @Override
    public int getItemCount() { return merges.size(); }

    class MergeHolder extends RecyclerView.ViewHolder
    {
        private final TextView survivor;
        private final TextView members;
        private final TextView confidence;
        private final MaterialSwitch toggle;

        public MergeHolder(@NonNull View itemView)
        {
            super(itemView);
            survivor = itemView.findViewById(R.id.reconciliation_item_survivor);
            members = itemView.findViewById(R.id.reconciliation_item_members);
            confidence = itemView.findViewById(R.id.reconciliation_item_confidence);
            toggle = itemView.findViewById(R.id.reconciliation_item_toggle);
        }
    }
}
