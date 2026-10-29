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
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.StoryCharacter;
import com.nimbusbg.audiobookcanvas.util.CastColor;
import com.nimbusbg.audiobookcanvas.viewmodels.CharactersViewModel.CharacterRow;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class CharactersAdapter extends RecyclerView.Adapter<CharactersAdapter.CharacterHolder>
{
    public interface SelectionListener
    {
        void onSelectionStarted();
        void onSelectionChanged(int selectedCount);
    }

    private List<CharacterRow> rows = new ArrayList<>();
    private SelectionListener selectionListener;

    // Selection tracked by stable StoryCharacter id so it survives LiveData refreshes.
    private final Set<Integer> selectedIds = new HashSet<>();
    private boolean selectionMode = false;

    public void setSelectionListener(SelectionListener listener)
    {
        this.selectionListener = listener;
    }

    public void setRows(List<CharacterRow> newRows)
    {
        // The Narrator, when present, leads the list; everyone else keeps their order.
        this.rows = CastColor.narratorFirst(newRows, row -> row.character.getName());
        List<String> names = new ArrayList<String>();
        for (CharacterRow row : this.rows)
        {
            names.add(row.character.getName());
        }
        CastColor.registerRoster(names);
        // Drop ids that no longer exist (e.g. just-merged losers became tombstoned).
        if (!selectedIds.isEmpty())
        {
            Set<Integer> present = new HashSet<>();
            for (CharacterRow row : this.rows) { present.add(row.character.getId()); }
            selectedIds.retainAll(present);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public CharacterHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.characters_item, parent, false);
        return new CharacterHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull CharacterHolder holder, int position)
    {
        CharacterRow row = rows.get(position);
        StoryCharacter character = row.character;
        Context context = holder.itemView.getContext();

        holder.name.setText(character.getName());
        holder.avatar.setText(CastColor.initials(character.getName()));
        holder.avatar.setTextColor(CastColor.onSolid(context, character.getName()));
        holder.avatar.setBackgroundTintList(ColorStateList.valueOf(CastColor.solid(context, character.getName())));

        // gender · age · role · prominence, skipping the schema's "nothing known"
        // placeholder values so the line only says things the LLM actually concluded.
        List<String> details = new ArrayList<>();
        addDetail(details, character.getGender(), "unknown");
        addDetail(details, character.getAge(), "unknown");
        addDetail(details, character.getRole(), "other");
        addDetail(details, character.getProminence(), null);
        holder.details.setText(android.text.TextUtils.join(" · ", details));
        holder.details.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);

        holder.stats.setText(context.getString(R.string.character_stats_format,
                row.sceneCount, row.lineCount));

        if (row.povSceneCount > 0)
        {
            holder.pov.setText(context.getString(R.string.character_pov_badge, row.povSceneCount));
            holder.pov.setVisibility(View.VISIBLE);
        }
        else
        {
            holder.pov.setVisibility(View.GONE);
        }

        if (row.aliases.isEmpty())
        {
            holder.aliases.setVisibility(View.GONE);
        }
        else
        {
            holder.aliases.setVisibility(View.VISIBLE);
            String joined = android.text.TextUtils.join(", ", row.aliases);
            holder.aliases.setText(context.getString(R.string.character_aliases_prefix, joined));
        }

        boolean isSelected = selectionMode && selectedIds.contains(character.getId());
        holder.check.setVisibility(isSelected ? View.VISIBLE : View.GONE);
        if (holder.itemView instanceof MaterialCardView)
        {
            // Selection tints the card (no stroke), matching the project shelf.
            MaterialCardView card = (MaterialCardView) holder.itemView;
            card.setStrokeWidth(0);
            card.setCardBackgroundColor(MaterialColors.getColor(card,
                    isSelected ? com.google.android.material.R.attr.colorSecondaryContainer
                               : com.google.android.material.R.attr.colorSurfaceContainerLow));
        }
    }

    /** Append a trimmed value unless it is empty or the field's "nothing known" placeholder. */
    private static void addDetail(List<String> details, String value, String placeholder)
    {
        if (value == null)
        {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.equalsIgnoreCase(placeholder))
        {
            return;
        }
        details.add(trimmed);
    }

    @Override
    public int getItemCount()
    {
        return rows.size();
    }

    private void startSelection(int characterId)
    {
        selectionMode = true;
        selectedIds.add(characterId);
        notifyDataSetChanged();
        if (selectionListener != null)
        {
            selectionListener.onSelectionStarted();
            selectionListener.onSelectionChanged(selectedIds.size());
        }
    }

    private void toggleSelection(int characterId)
    {
        if (selectedIds.contains(characterId)) { selectedIds.remove(characterId); }
        else { selectedIds.add(characterId); }
        notifyDataSetChanged();
        if (selectionListener != null)
        {
            selectionListener.onSelectionChanged(selectedIds.size());
        }
    }

    public void clearSelection()
    {
        if (!selectionMode && selectedIds.isEmpty()) { return; }
        selectionMode = false;
        selectedIds.clear();
        notifyDataSetChanged();
    }

    public boolean isInSelectionMode() { return selectionMode; }

    public List<Integer> getSelectedIds() { return new ArrayList<>(selectedIds); }

    /** Selected characters in current display order — for the survivor-pick dialog. */
    public List<StoryCharacter> getSelectedCharacters()
    {
        List<StoryCharacter> selected = new ArrayList<>();
        for (CharacterRow row : rows)
        {
            if (selectedIds.contains(row.character.getId()))
            {
                selected.add(row.character);
            }
        }
        return selected;
    }

    class CharacterHolder extends RecyclerView.ViewHolder
    {
        private final TextView avatar;
        private final TextView name;
        private final TextView details;
        private final TextView stats;
        private final TextView pov;
        private final TextView aliases;
        private final ImageView check;

        CharacterHolder(@NonNull View itemView)
        {
            super(itemView);
            avatar = itemView.findViewById(R.id.character_item_avatar);
            name = itemView.findViewById(R.id.character_item_name);
            details = itemView.findViewById(R.id.character_item_details);
            stats = itemView.findViewById(R.id.character_item_stats);
            pov = itemView.findViewById(R.id.character_item_pov);
            aliases = itemView.findViewById(R.id.character_item_aliases);
            check = itemView.findViewById(R.id.character_item_check);

            itemView.setOnClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) { return; }
                if (selectionMode) { toggleSelection(rows.get(pos).character.getId()); }
            });
            itemView.setOnLongClickListener(v -> {
                int pos = getBindingAdapterPosition();
                if (pos == RecyclerView.NO_POSITION) { return false; }
                if (!selectionMode) { startSelection(rows.get(pos).character.getId()); }
                return true;
            });
        }
    }
}
