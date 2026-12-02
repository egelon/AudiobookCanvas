package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.widget.TextViewCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.Scene;
import com.nimbusbg.audiobookcanvas.data.repository.SceneAudioOrchestrator.SceneStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
 *
 * <p>The scene's AUDIO overrides those three while there is something to say about it
 * ({@link #rowState}): a running job shows <b>Generating</b> with its progress bar, or
 * <b>Waiting</b> with a running bar while it waits for something else, and a caption under the
 * bar saying what it is doing or waiting for ({@link #setSceneStatus}); a ready scene whose
 * automatic audio is held back until the book's genre settles shows <b>Waiting</b> and why
 * ({@link #setDeferredUntilChunk}). A wait must never look like a stuck scene.</p>
 *
 * <p>A scene whose last premium job baked no page ({@code scene.last_error}, stored by the audio
 * orchestrator) shows <b>Failed</b> with those words as its caption while nothing runs for it.</p>
 */
public class SceneAdapter extends RecyclerView.Adapter<SceneAdapter.SceneHolder>
{
    private List<Scene> scenes = new ArrayList<>();
    // Ids of scenes whose overlapping extraction chunks are all done; never null.
    private Set<Integer> readyIds = new HashSet<>();
    // Scene id -> what its actively-running audio job is doing; never null.
    private Map<Integer, SceneStatus> sceneStatus = new HashMap<>();
    // Chunks that must be processed before automatic audio starts; null when it is not held back.
    @Nullable
    private Integer deferredUntilChunk;
    private int processedChunks;
    private OnSceneClickListener listener;

    public interface OnSceneClickListener
    {
        void onSceneClicked(Scene scene);
    }

    public SceneAdapter()
    {
        // A status update re-binds every row. With stable ids each row keeps its own views, so
        // a waiting row's running bar is not restarted by its neighbour's progress.
        setHasStableIds(true);
    }

    @Override
    public long getItemId(int position)
    {
        return scenes.get(position).getId();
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

        // What this scene's audio job is doing, when one is actively running.
        SceneStatus job = sceneStatus.get(scene.getId());
        boolean reviewed = "REVIEWED".equals(scene.getState());
        String lastError = scene.getLastError();
        boolean failed = lastError != null && !lastError.trim().isEmpty();
        RowState state = rowState(job != null, job != null && job.waiting, deferredUntilChunk != null,
                readyIds.contains(scene.getId()), reviewed, failed);

        // State re-tints the row in place: pill (ink dot + container + on-container
        // text) and, for scenes waiting on the user, a warmer card ground.
        Context context = holder.itemView.getContext();
        StatusStyle status = statusStyle(state, reviewed);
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
        if (job != null)
        {
            showJobProgress(holder.generatingProgress, job);
        }
        else
        {
            // Held back for the genre: nothing runs, so no bar (a list of running bars would
            // say the opposite). The pill and the caption carry it.
            holder.generatingProgress.setVisibility(View.GONE);
        }

        String caption = job != null ? job.caption : null;
        if (state == RowState.FAILED)
        {
            caption = lastError;
        }
        else if (state == RowState.WAITING_GENRE)
        {
            caption = context.getString(R.string.scene_caption_wait_genre,
                    deferredChunk(processedChunks, deferredUntilChunk), deferredUntilChunk);
        }
        holder.sceneCaption.setText(caption);
        holder.sceneCaption.setVisibility(caption != null ? View.VISIBLE : View.GONE);
    }

    /** The job's bar: its 0..1 progress, or a running bar while it waits (nothing to count). */
    private static void showJobProgress(LinearProgressIndicator bar, SceneStatus job)
    {
        if (bar.isIndeterminate() != job.waiting)
        {
            // Material indicators may not switch mode while shown.
            bar.setVisibility(View.INVISIBLE);
            bar.setIndeterminate(job.waiting);
        }
        if (!job.waiting)
        {
            bar.setProgress((int) (job.fraction * 100));
        }
        bar.setVisibility(View.VISIBLE);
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

    /** What a row's pill says, in the order {@link #rowState} tries them. */
    enum RowState { GENERATING, WAITING_JOB, FAILED, WAITING_GENRE, REVIEWED, NEEDS_REVIEW, EXTRACTING }

    /**
     * Pure: a row's state. A running audio job wins (waiting, when it waits for something else
     * to finish); then a scene whose last premium job failed (its stored error); then a READY
     * scene whose automatic audio is held back for the genre, reviewed or not (both are queued
     * once it settles); then the review states as before.
     *
     * @param running        an audio job for the scene is actively running
     * @param jobWaits       that job is waiting; means nothing without {@code running}
     * @param soundsDeferred automatic audio is held back until the book's genre has settled
     * @param ready          every chunk overlapping the scene is processed
     * @param reviewed       the user marked the scene reviewed
     * @param failed         the scene stores the error of a premium job that baked no page
     */
    static RowState rowState(boolean running, boolean jobWaits, boolean soundsDeferred, boolean ready,
                             boolean reviewed, boolean failed)
    {
        if (running)
        {
            return jobWaits ? RowState.WAITING_JOB : RowState.GENERATING;
        }
        if (failed)
        {
            return RowState.FAILED;
        }
        if (soundsDeferred && ready)
        {
            return RowState.WAITING_GENRE;
        }
        if (reviewed)
        {
            return RowState.REVIEWED;
        }
        return ready ? RowState.NEEDS_REVIEW : RowState.EXTRACTING;
    }

    /** Pure: the "n" of "chunk n of m" — chunks processed so far, never more than are needed. */
    static int deferredChunk(int processedChunks, int settleChunks)
    {
        return Math.max(0, Math.min(processedChunks, settleChunks));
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

    /**
     * Generating → in progress; waiting → waiting; failed → error (it waits on the user: a key or
     * credits to fix); REVIEWED → done; ready-but-unreviewed → review; else processing. A scene held back for the genre still waits on the user until it is
     * reviewed, so it keeps that card ground: only its pill and caption change.
     */
    private static StatusStyle statusStyle(RowState state, boolean reviewed)
    {
        switch (state)
        {
            case GENERATING:
                return new StatusStyle(R.color.status_in_progress, R.color.status_in_progress_container,
                        R.color.status_in_progress_on_container, R.string.review_scene_status_generating, false);
            case WAITING_JOB:
                return new StatusStyle(R.color.status_waiting, R.color.status_waiting_container,
                        R.color.status_waiting_on_container, R.string.review_scene_status_waiting, false);
            case FAILED:
                return new StatusStyle(R.color.status_error, R.color.status_error_container,
                        R.color.status_error_on_container, R.string.review_scene_status_failed, true);
            case WAITING_GENRE:
                return new StatusStyle(R.color.status_waiting, R.color.status_waiting_container,
                        R.color.status_waiting_on_container, R.string.review_scene_status_waiting, !reviewed);
            case REVIEWED:
                return new StatusStyle(R.color.status_done, R.color.status_done_container,
                        R.color.status_done_on_container, R.string.review_scene_status_reviewed, false);
            case NEEDS_REVIEW:
                return new StatusStyle(R.color.status_review, R.color.status_review_container,
                        R.color.status_review_on_container, R.string.review_scene_status_needs_review, true);
            default:
                return new StatusStyle(R.color.status_processing, R.color.status_processing_container,
                        R.color.status_processing_on_container, R.string.review_scene_status_extracting, false);
        }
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

    /**
     * Supplies what each actively-running audio job is doing (the audio orchestrator's
     * {@code getSceneStatus}): its progress, its caption and whether it waits.
     */
    public void setSceneStatus(Map<Integer, SceneStatus> sceneStatus)
    {
        this.sceneStatus = sceneStatus != null ? sceneStatus : new HashMap<>();
        notifyDataSetChanged();
    }

    /**
     * Says whether automatic audio is held back until the book's genre has settled, and how far
     * along that is: READY scenes then show Waiting and "chunk n of m".
     *
     * @param settleChunks    chunks that must be processed first; null when nothing is held back
     * @param processedChunks chunks processed so far (shown capped at {@code settleChunks})
     */
    public void setDeferredUntilChunk(@Nullable Integer settleChunks, int processedChunks)
    {
        if (Objects.equals(deferredUntilChunk, settleChunks)
                && (settleChunks == null || this.processedChunks == processedChunks))
        {
            return;   // nothing a row shows has changed
        }
        this.deferredUntilChunk = settleChunks;
        this.processedChunks = processedChunks;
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
        private final LinearProgressIndicator generatingProgress;
        private final TextView sceneCaption;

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
            sceneCaption = itemView.findViewById(R.id.scene_caption);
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
