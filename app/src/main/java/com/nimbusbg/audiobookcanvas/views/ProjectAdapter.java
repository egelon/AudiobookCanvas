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
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;
import com.nimbusbg.audiobookcanvas.util.BookCloth;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class ProjectAdapter extends RecyclerView.Adapter<ProjectAdapter.ProjectHolder>
{
    private List<ProjectWithMetadata> projects = new ArrayList<ProjectWithMetadata>();
    private OnProjectClickListener listener;
    private SelectionListener selectionListener;

    // Multi-select state. Selected projects are tracked by their stable project id
    // (not adapter position) so the selection survives list refreshes from LiveData.
    private final Set<Integer> selectedProjectIds = new HashSet<Integer>();
    private boolean selectionMode = false;

    @NonNull
    @Override
    public ProjectHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        //This is where we inflate the layout (where we set how the rows are going to look like)
        //we use our project_item.xml for this
        View projectView = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.project_item, parent, false);

        return new ProjectHolder(projectView);
    }

    public interface OnProjectClickListener
    {
        void onProjectClicked(ProjectWithMetadata project);
    }

    /**
     * Notifies the host fragment about selection-mode lifecycle so it can drive a
     * contextual action bar (start it, update its title, finish it).
     */
    public interface SelectionListener
    {
        void onSelectionStarted();
        void onSelectionChanged(int selectedCount);
    }

    public void setOnProjectClickListener(OnProjectClickListener listener)
    {
        this.listener = listener;
    }

    public void setSelectionListener(SelectionListener selectionListener)
    {
        this.selectionListener = selectionListener;
    }

    @Override
    public void onBindViewHolder(@NonNull ProjectHolder holder, int position)
    {
        //here we set the values to each recycler view item
        ProjectWithMetadata currentProject = projects.get(position);
        Context context = holder.itemView.getContext();
        String title = BookCloth.displayTitle(
                currentProject.audiobookData != null ? currentProject.audiobookData.getBookTitle() : null,
                currentProject.project.getProjectName());
        holder.projName.setText(title);

        // Spine: the book's cloth colour + gilt monogram
        holder.spine.setBackgroundColor(BookCloth.forProject(context, currentProject.project.getId()));
        holder.monogram.setText(BookCloth.monogram(title));

        holder.meta.setText(metaLine(currentProject));
        holder.meta.setVisibility(holder.meta.getText().length() == 0 ? View.GONE : View.VISIBLE);

        int inkRes;
        int containerRes;
        int onContainerRes;
        int statusTextRes;
        if (Boolean.TRUE.equals(currentProject.project.getCompleted()))
        {
            inkRes = R.color.status_done;
            containerRes = R.color.status_done_container;
            onContainerRes = R.color.status_done_on_container;
            statusTextRes = R.string.project_status_completed;
        }
        else if (currentProject.project.getLastProcessedBlockId() == 0)
        {
            inkRes = R.color.status_idle;
            containerRes = R.color.status_idle_container;
            onContainerRes = R.color.status_idle_on_container;
            statusTextRes = R.string.project_status_not_started;
        }
        else
        {
            inkRes = R.color.status_in_progress;
            containerRes = R.color.status_in_progress_container;
            onContainerRes = R.color.status_in_progress_on_container;
            statusTextRes = R.string.project_status_in_progress;
        }
        int ink = ContextCompat.getColor(context, inkRes);
        holder.completedText.setText(statusTextRes);
        holder.completedText.setTextColor(ContextCompat.getColor(context, onContainerRes));
        holder.completedText.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(context, containerRes)));
        TextViewCompat.setCompoundDrawableTintList(holder.completedText, ColorStateList.valueOf(ink));

        // Selection: the card tints to the secondary container and a check takes
        // the chevron's slot. Driven manually rather than via MaterialCardView's
        // checked overlay, which could get visually stuck when toggled off.
        boolean isSelected = selectionMode && selectedProjectIds.contains(currentProject.project.getId());
        holder.chevron.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
        holder.check.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        if (holder.itemView instanceof MaterialCardView)
        {
            MaterialCardView card = (MaterialCardView) holder.itemView;
            card.setCardBackgroundColor(isSelected
                    ? MaterialColors.getColor(card, com.google.android.material.R.attr.colorSecondaryContainer)
                    : ContextCompat.getColor(context, R.color.book_card));
            card.setStrokeWidth(0);
        }
    }

    /** "Author · Language", either half optional. */
    private static String metaLine(ProjectWithMetadata project)
    {
        StringBuilder sb = new StringBuilder();
        if (project.audiobookData != null)
        {
            String author = project.audiobookData.getAuthor();
            if (author != null && !author.trim().isEmpty())
            {
                sb.append(author.trim());
            }
            String language = project.audiobookData.getLanguage();
            if (language != null && !language.trim().isEmpty())
            {
                String display = Locale.forLanguageTag(language.trim().replace('_', '-')).getDisplayLanguage();
                if (display == null || display.isEmpty())
                {
                    display = language.trim();
                }
                if (sb.length() > 0)
                {
                    sb.append(" · ");
                }
                sb.append(display);
            }
        }
        return sb.toString();
    }

    @Override
    public int getItemCount()
    {
        //how many items do we want to display
        return projects.size();
    }

    public void setProjects(List<ProjectWithMetadata> projects)
    {
        //update our items when the LiveData has updated
        this.projects = projects;

        // Drop any selected ids that no longer exist (e.g. just-deleted projects) so a
        // stale selection can't linger.
        if (!selectedProjectIds.isEmpty())
        {
            Set<Integer> presentIds = new HashSet<Integer>();
            if (projects != null)
            {
                for (ProjectWithMetadata project : projects)
                {
                    presentIds.add(project.project.getId());
                }
            }
            selectedProjectIds.retainAll(presentIds);
        }
        notifyDataSetChanged();
    }

    private void toggleSelection(ProjectWithMetadata project)
    {
        int id = project.project.getId();
        if (selectedProjectIds.contains(id))
        {
            selectedProjectIds.remove(id);
        }
        else
        {
            selectedProjectIds.add(id);
        }
        notifyDataSetChanged();
        if (selectionListener != null)
        {
            selectionListener.onSelectionChanged(selectedProjectIds.size());
        }
    }

    private void startSelection(ProjectWithMetadata project)
    {
        selectionMode = true;
        selectedProjectIds.add(project.project.getId());
        notifyDataSetChanged();
        if (selectionListener != null)
        {
            selectionListener.onSelectionStarted();
            selectionListener.onSelectionChanged(selectedProjectIds.size());
        }
    }

    /**
     * Re-enters selection mode with a previously saved set of ids (e.g. after a
     * configuration change). The host fragment is responsible for restoring its
     * contextual action bar from the same saved state.
     */
    public void restoreSelection(List<Integer> ids)
    {
        if (ids == null || ids.isEmpty())
        {
            return;
        }
        selectionMode = true;
        selectedProjectIds.addAll(ids);
        notifyDataSetChanged();
    }

    /** Leaves selection mode and clears the selection. Driven by the action bar closing. */
    public void clearSelection()
    {
        if (!selectionMode && selectedProjectIds.isEmpty())
        {
            return;
        }
        selectionMode = false;
        selectedProjectIds.clear();
        notifyDataSetChanged();
    }

    public boolean isInSelectionMode()
    {
        return selectionMode;
    }

    public List<Integer> getSelectedIds()
    {
        return new ArrayList<Integer>(selectedProjectIds);
    }

    class ProjectHolder extends RecyclerView.ViewHolder
    {
        private final View spine;
        private final TextView monogram;
        private final TextView projName;
        private final TextView meta;
        private final TextView completedText;
        private final ImageView chevron;
        private final ImageView check;

        public ProjectHolder(@NonNull View itemView)
        {
            //binds views from our item layout xml to variables, so we can use them in onBindViewHolder
            super(itemView);
            spine = itemView.findViewById(R.id.project_item_spine);
            monogram = itemView.findViewById(R.id.project_item_monogram);
            projName = itemView.findViewById(R.id.project_item_proj_name);
            meta = itemView.findViewById(R.id.project_item_meta);
            completedText = itemView.findViewById(R.id.project_item_proj_completed);
            chevron = itemView.findViewById(R.id.project_item_chevron);
            check = itemView.findViewById(R.id.project_item_check);
            itemView.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    int position = getBindingAdapterPosition();
                    if(position == RecyclerView.NO_POSITION) {
                        return;
                    }
                    ProjectWithMetadata project = projects.get(position);
                    if(selectionMode) {
                        // In selection mode a tap toggles selection instead of opening.
                        toggleSelection(project);
                    } else if(listener != null) {
                        listener.onProjectClicked(project);
                    }
                }
            });
            itemView.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    int position = getBindingAdapterPosition();
                    if(position == RecyclerView.NO_POSITION) {
                        return false;
                    }
                    if(!selectionMode) {
                        // A long press enters selection mode and selects this item.
                        startSelection(projects.get(position));
                    }
                    return true;
                }
            });
        }
    }
}
