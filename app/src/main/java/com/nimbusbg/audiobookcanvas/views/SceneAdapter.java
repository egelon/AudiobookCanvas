package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Rows for the "Preparing Text File" SCENE list (2026-07-04 scene-anchored plan, Phase 3):
 * one card per detected {@link Scene}, ordered by the caller (ascending {@code start_offset}).
 * Each row shows the scene's position, its description, the derived atmosphere pair and — for
 * first-person scenes — a "POV: name" caption, with a status telltale derived from:
 * <ul>
 *   <li><b>PENDING</b> — overlapping extraction chunks are still processing (muted/waiting),</li>
 *   <li><b>READY</b> — extraction done, not yet reviewed (review color),</li>
 *   <li><b>REVIEWED</b> — the user marked the scene reviewed (done color).</li>
 * </ul>
 * Readiness is DERIVED (never stored) and supplied by the fragment via {@link #setReadyIds}
 * from {@code SceneReadiness.readySceneIds}; the {@code REVIEWED} decision lives on
 * {@code scene.state}.
 */
public class SceneAdapter extends RecyclerView.Adapter<SceneAdapter.SceneHolder>
{
    private List<Scene> scenes = new ArrayList<>();
    // Ids of scenes whose overlapping extraction chunks are all done; never null.
    private Set<Integer> readyIds = new HashSet<>();
    // Scene id -> 0..1 progress of an actively-running audio job; never null.
    private java.util.Map<Integer, Double> generatingProgress = new java.util.HashMap<>();
    private OnSceneClickListener listener;

    public interface OnSceneClickListener
    {
        void onSceneClicked(Scene scene);
    }

    public void setOnSceneClickListener(OnSceneClickListener listener)
    {
        this.listener = listener;
    }

    @NonNull
    @Override
    public SceneHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        View sceneItemView = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.scene_item, parent, false);
        return new SceneHolder(sceneItemView);
    }

    @Override
    public void onBindViewHolder(@NonNull SceneHolder holder, int position)
    {
        Scene scene = scenes.get(position);

        // Position in the source-ordered list, 1-based — the number the user thinks in.
        holder.sceneNumber.setText(holder.itemView.getContext()
                .getString(R.string.scene_row_number, position + 1));

        String description = scene.getDescription();
        if (description == null || description.trim().isEmpty())
        {
            description = holder.itemView.getContext()
                    .getString(R.string.scene_description_placeholder);
        }
        holder.sceneDescription.setText(description);

        holder.sceneAtmosphere.setText(atmosphereLabel(holder.itemView, scene));

        String pov = scene.getPovCharacterName();
        if (pov != null && !pov.trim().isEmpty())
        {
            holder.scenePov.setText(holder.itemView.getContext()
                    .getString(R.string.scene_pov_caption, pov));
            holder.scenePov.setVisibility(View.VISIBLE);
        }
        else
        {
            holder.scenePov.setVisibility(View.GONE);
        }

        // Audio job actively running for this scene -> determinate progress bar.
        Double fraction = generatingProgress.get(scene.getId());

        // State re-tints the row in place: pill (ink dot + container + on-container
        // text) and, for scenes waiting on the user, a warmer card ground.
        Context context = holder.itemView.getContext();
        StatusStyle status = statusStyle(scene, fraction != null);
        int ink = ContextCompat.getColor(context, status.ink);
        holder.statusPill.setText(status.label);
        holder.statusPill.setTextColor(ContextCompat.getColor(context, status.onContainer));
        holder.statusPill.setBackgroundTintList(
                ColorStateList.valueOf(ContextCompat.getColor(context, status.container)));
        TextViewCompat.setCompoundDrawableTintList(holder.statusPill, ColorStateList.valueOf(ink));
        holder.statusTelltale.setColorFilter(ink);
        if (holder.itemView instanceof MaterialCardView)
        {
            MaterialCardView card = (MaterialCardView) holder.itemView;
            card.setCardBackgroundColor(status.needsUser
                    ? ContextCompat.getColor(context, R.color.book_card)
                    : MaterialColors.getColor(card, com.google.android.material.R.attr.colorSurfaceContainerLow));
        }
        if (fraction != null)
        {
            holder.generatingProgress.setProgress((int) (fraction * 100));
            holder.generatingProgress.setVisibility(View.VISIBLE);
        }
        else
        {
            holder.generatingProgress.setVisibility(View.GONE);
        }
    }

    /** "primary · secondary" caption; degrades to whichever family exists, else empty. */
    private String atmosphereLabel(View itemView, Scene scene)
    {
        String primary = scene.getPrimaryAtmosphere();
        String secondary = scene.getSecondaryAtmosphere();
        boolean hasPrimary = primary != null && !primary.trim().isEmpty();
        boolean hasSecondary = secondary != null && !secondary.trim().isEmpty();
        if (hasPrimary && hasSecondary)
        {
            return itemView.getContext().getString(R.string.scene_atmosphere_pair, primary, secondary);
        }
        if (hasPrimary)
        {
            return primary;
        }
        if (hasSecondary)
        {
            return secondary;
        }
        return "";
    }

    /** Colour roles + label for one scene state. */
    private static final class StatusStyle
    {
        final int ink;
        final int container;
        final int onContainer;
        final int label;
        final boolean needsUser;

        StatusStyle(int ink, int container, int onContainer, int label, boolean needsUser)
        {
            this.ink = ink;
            this.container = container;
            this.onContainer = onContainer;
            this.label = label;
            this.needsUser = needsUser;
        }
    }

    /** Generating → in progress; REVIEWED → done; ready-but-unreviewed → review; else processing. */
    private StatusStyle statusStyle(Scene scene, boolean generating)
    {
        if (generating)
        {
            return new StatusStyle(R.color.status_in_progress, R.color.status_in_progress_container,
                    R.color.status_in_progress_on_container, R.string.review_scene_status_generating, false);
        }
        if ("REVIEWED".equals(scene.getState()))
        {
            return new StatusStyle(R.color.status_done, R.color.status_done_container,
                    R.color.status_done_on_container, R.string.review_scene_status_reviewed, false);
        }
        if (readyIds.contains(scene.getId()))
        {
            return new StatusStyle(R.color.status_review, R.color.status_review_container,
                    R.color.status_review_on_container, R.string.review_scene_status_needs_review, true);
        }
        return new StatusStyle(R.color.status_processing, R.color.status_processing_container,
                R.color.status_processing_on_container, R.string.review_scene_status_extracting, false);
    }

    @Override
    public int getItemCount()
    {
        return scenes.size();
    }

    /** Replaces the displayed scenes (already ordered by start_offset by the caller). */
    public void setScenes(List<Scene> scenes)
    {
        this.scenes = scenes != null ? scenes : new ArrayList<>();
        notifyDataSetChanged();
    }

    /** Supplies the derived ready-scene ids (from {@code SceneReadiness.readySceneIds}). */
    public void setReadyIds(Set<Integer> readyIds)
    {
        this.readyIds = readyIds != null ? readyIds : new HashSet<>();
        notifyDataSetChanged();
    }

    /** Supplies the running scenes' 0..1 progress (from the audio orchestrator). */
    public void setGeneratingProgress(java.util.Map<Integer, Double> generatingProgress)
    {
        this.generatingProgress = generatingProgress != null
                ? generatingProgress : new java.util.HashMap<>();
        notifyDataSetChanged();
    }

    class SceneHolder extends RecyclerView.ViewHolder
    {
        private final TextView sceneNumber;
        private final TextView sceneDescription;
        private final TextView sceneAtmosphere;
        private final TextView scenePov;
        private final ImageView statusTelltale;
        private final TextView statusPill;
        private final com.google.android.material.progressindicator.LinearProgressIndicator generatingProgress;

        public SceneHolder(@NonNull View itemView)
        {
            super(itemView);
            sceneNumber = itemView.findViewById(R.id.scene_number);
            sceneDescription = itemView.findViewById(R.id.scene_description);
            sceneAtmosphere = itemView.findViewById(R.id.scene_atmosphere);
            scenePov = itemView.findViewById(R.id.scene_pov);
            statusTelltale = itemView.findViewById(R.id.scene_status_telltale);
            statusPill = itemView.findViewById(R.id.scene_status_pill);
            generatingProgress = itemView.findViewById(R.id.scene_generating_progress);
            itemView.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if (listener != null && position != RecyclerView.NO_POSITION)
                {
                    listener.onSceneClicked(scenes.get(position));
                }
            });
        }
    }
}
