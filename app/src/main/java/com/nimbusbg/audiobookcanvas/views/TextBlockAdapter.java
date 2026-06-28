package com.nimbusbg.audiobookcanvas.views;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.nimbusbg.audiobookcanvas.R;
import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterLine;
import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;
import com.nimbusbg.audiobookcanvas.data.local.relations.TextBlockWithData;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class TextBlockAdapter extends RecyclerView.Adapter<TextBlockAdapter.TextBlockHolder>
{
    // Max speaker-attributed preview lines shown per processed chunk card.
    private static final int MAX_PREVIEW_LINES = 3;

    private List<TextBlockWithData> textBlocks = new ArrayList<>();
    // name -> gender ("male"/"female"/other) for tinting speaker labels; never null.
    private Map<String, String> castGenders = new HashMap<>();
    private TextBlockAdapter.OnTextBlockClickListener listener;

    @NonNull
    @Override
    public TextBlockAdapter.TextBlockHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType)
    {
        //This is where we inflate the layout (where we set how the rows are going to look like)
        //we use our text_block_item.xml for this
        View textBlockItemView = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.text_block_item, parent, false);

        return new TextBlockAdapter.TextBlockHolder(textBlockItemView);
    }

    public interface OnTextBlockClickListener
    {
        void onTextBlockClicked(TextBlock textBlock);
    }

    public void setOnTextBlockClickListener(TextBlockAdapter.OnTextBlockClickListener listener)
    {
        this.listener = listener;
    }

    @Override
    public void onBindViewHolder(@NonNull TextBlockAdapter.TextBlockHolder holder, int position)
    {
        //here we set the values to each recycler view item
        TextBlockWithData currentData = textBlocks.get(position);
        TextBlock currentTextBlock = currentData.textBlock;
        holder.textBlockId.setText(String.valueOf(currentTextBlock.getId()));

        // Default: hide the speaker preview, show the snippet. Overridden below for processed blocks.
        holder.speakerLines.removeAllViews();
        holder.speakerLines.setVisibility(View.GONE);
        holder.textBlockSnippet.setVisibility(View.VISIBLE);

        int completedColor;
        switch(currentTextBlock.getState())
        {
            case WAITING_RESPONSE:
            {
                holder.textBlockSnippet.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
                holder.textBlockSnippet.setText("AI is thinking...");
                completedColor = holder.itemView.getResources().getColor(R.color.textblock_waiting_api);
                break;
            }
            case NOT_REVIEWED:
            case REVIEWED:
            {
                completedColor = holder.itemView.getResources().getColor(
                        currentTextBlock.getState() == com.nimbusbg.audiobookcanvas.data.local.entities.BlockState.REVIEWED
                                ? R.color.textblock_done
                                : R.color.textblock_not_reviewed);
                bindSpeakerPreview(holder, currentData);
                break;
            }
            case ERROR:
            {
                holder.textBlockSnippet.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
                holder.textBlockSnippet.setText("Could not get response from the AI\n" + currentTextBlock.getText());
                completedColor = holder.itemView.getResources().getColor(R.color.textblock_error);
                break;
            }
            case NOT_REQUESTED:
            default:
            {
                holder.textBlockSnippet.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
                holder.textBlockSnippet.setText(currentTextBlock.getText());
                completedColor = holder.itemView.getResources().getColor(R.color.textblock_not_requested);
                break;
            }
        }

        holder.completedTelltale.setColorFilter(completedColor);
    }

    /**
     * Renders the first {@link #MAX_PREVIEW_LINES} CharacterLines (ordered by start index) as
     * "Speaker: line…" rows, tinting each speaker label by the resolved gender. Falls back to the
     * raw chunk text snippet when the block carries no lines.
     */
    private void bindSpeakerPreview(TextBlockHolder holder, TextBlockWithData data)
    {
        List<CharacterLine> lines = data.characterLines;
        if (lines == null || lines.isEmpty())
        {
            // No attributed lines available — fall back to the chunk text.
            holder.speakerLines.setVisibility(View.GONE);
            holder.textBlockSnippet.setVisibility(View.VISIBLE);
            holder.textBlockSnippet.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            holder.textBlockSnippet.setText(data.textBlock.getText());
            return;
        }

        List<CharacterLine> sorted = new ArrayList<>(lines);
        Collections.sort(sorted, (a, b) -> Integer.compare(a.getStartIndex(), b.getStartIndex()));

        holder.textBlockSnippet.setVisibility(View.GONE);
        holder.speakerLines.setVisibility(View.VISIBLE);
        holder.speakerLines.removeAllViews();

        LayoutInflater inflater = LayoutInflater.from(holder.itemView.getContext());
        int count = Math.min(MAX_PREVIEW_LINES, sorted.size());
        for (int i = 0; i < count; i++)
        {
            CharacterLine line = sorted.get(i);
            View row = inflater.inflate(R.layout.text_block_speaker_line, holder.speakerLines, false);
            TextView speaker = row.findViewById(R.id.speaker_label);
            TextView text = row.findViewById(R.id.speaker_line);

            String name = line.getCharacterName();
            speaker.setText(name);
            speaker.setBackgroundResource(genderDrawable(name));
            text.setText(line.getLine());

            holder.speakerLines.addView(row);
        }
    }

    private int genderDrawable(String characterName)
    {
        String gender = characterName == null ? null : castGenders.get(characterName);
        if ("male".equals(gender))
        {
            return R.drawable.chip_voice_male;
        }
        if ("female".equals(gender))
        {
            return R.drawable.chip_voice_female;
        }
        return R.drawable.chip_voice_general;
    }

    @Override
    public int getItemCount()
    {
        //how many items do we want to display
        return textBlocks.size();
    }

    /** Replaces the displayed blocks (already filtered/ordered by the caller). */
    public void setTextBlocks(List<TextBlockWithData> blocks)
    {
        this.textBlocks = blocks != null ? blocks : new ArrayList<>();
        notifyDataSetChanged();
    }

    /** Supplies the current active-cast name→gender map used to tint speaker labels. */
    public void setActiveCast(Map<String, String> nameToGender)
    {
        this.castGenders = nameToGender != null ? nameToGender : new HashMap<>();
        notifyDataSetChanged();
    }

    class TextBlockHolder extends RecyclerView.ViewHolder
    {
        private final TextView textBlockId;
        private final TextView textBlockSnippet;
        private final LinearLayout speakerLines;
        private final ImageView completedTelltale;

        public TextBlockHolder(@NonNull View itemView)
        {
            //binds views from our item layout xml to variables, so we can use them in onBindViewHolder
            super(itemView);
            textBlockId = itemView.findViewById(R.id.text_block_id);
            textBlockSnippet = itemView.findViewById(R.id.text_block_snippet);
            speakerLines = itemView.findViewById(R.id.text_block_speaker_lines);
            completedTelltale = itemView.findViewById(R.id.text_block_completed_telltale);
            itemView.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if(listener != null && position != RecyclerView.NO_POSITION) {
                    listener.onTextBlockClicked(textBlocks.get(position).textBlock);
                }
            });
        }
    }
}
