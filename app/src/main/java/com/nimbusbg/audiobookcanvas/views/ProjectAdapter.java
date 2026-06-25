package com.nimbusbg.audiobookcanvas.views;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.relations.ProjectWithMetadata;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
        holder.projId.setText(String.valueOf(currentProject.project.getId()));
        holder.projName.setText(currentProject.project.getProjectName());
        boolean isCompleted = currentProject.project.getCompleted();

        Context context = holder.itemView.getContext();
        int completedColor;
        String statusText;
        if(isCompleted)
        {
            //User completed this project
            completedColor = ContextCompat.getColor(context, R.color.status_done);
            statusText = "Completed";
        }
        else if(currentProject.project.getLastProcessedBlockId() == 0)
        {
            //User has created, but hasn't started this project yet
            completedColor = ContextCompat.getColor(context, R.color.status_idle);
            statusText = "Not started";
        }
        else
        {
            //User has started this project
            completedColor = ContextCompat.getColor(context, R.color.status_in_progress);
            statusText = "In progress";
        }
        holder.completedText.setText(statusText);
        holder.completedTelltale.setColorFilter(completedColor);

        // Reflect selection state. We drive the visuals manually (stroke + a dedicated
        // check icon) rather than via MaterialCardView's built-in checked overlay, which
        // could get visually stuck when toggled off. In selection mode the trailing
        // chevron is hidden and a check appears in its slot for selected items.
        boolean isSelected = selectionMode && selectedProjectIds.contains(currentProject.project.getId());
        holder.chevron.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
        holder.check.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        if (holder.itemView instanceof MaterialCardView)
        {
            MaterialCardView card = (MaterialCardView) holder.itemView;
            if (isSelected)
            {
                card.setStrokeColor(ContextCompat.getColor(context, R.color.md_primary));
                card.setStrokeWidth(Math.round(2 * context.getResources().getDisplayMetrics().density));
            }
            else
            {
                card.setStrokeColor(ContextCompat.getColor(context, R.color.md_outline_variant));
                card.setStrokeWidth(Math.round(context.getResources().getDisplayMetrics().density));
            }
        }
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
        private final TextView projId;
        private final TextView projName;
        private final TextView completedText;
        private final ImageView completedTelltale;
        private final ImageView chevron;
        private final ImageView check;

        public ProjectHolder(@NonNull View itemView)
        {
            //binds views from our item layout xml to variables, so we can use them in onBindViewHolder
            super(itemView);
            projId = itemView.findViewById(R.id.project_item_proj_id);
            projName = itemView.findViewById(R.id.project_item_proj_name);
            completedText = itemView.findViewById(R.id.project_item_proj_completed);
            completedTelltale = itemView.findViewById(R.id.project_item_proj_completed_telltale);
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
