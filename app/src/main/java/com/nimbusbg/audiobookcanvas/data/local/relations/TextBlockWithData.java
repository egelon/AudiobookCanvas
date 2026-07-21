package com.nimbusbg.audiobookcanvas.data.local.relations;

import androidx.room.Embedded;

import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import java.io.Serializable;

/**
 * Read shape for the extraction-chunk list. Phase 5 of the 2026-07-04 scene-anchored
 * plan removed the old relations: lines are span-anchored (no {@code text_block_id}
 * to join on — fetch them via {@code CharacterLineDao.getLinesInRange}) and the
 * legacy {@code MusicTrack} model is gone. Only the embedded block remains; the
 * wrapper survives so existing consumers ({@code data.textBlock}) stay stable.
 */
public class TextBlockWithData implements Serializable
{
    @Embedded public TextBlock textBlock;
}
