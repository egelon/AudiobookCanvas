package com.nimbusbg.audiobookcanvas.data.listeners;

import com.nimbusbg.audiobookcanvas.data.local.entities.CharacterAlias;

import java.util.List;

public interface AliasesLoadedListener
{
    void onAliasesLoaded(List<CharacterAlias> aliases);
}
