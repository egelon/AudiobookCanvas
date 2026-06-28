package com.nimbusbg.audiobookcanvas.data.network;

import java.util.List;

/** Parsed cast-update response: the consolidated cast returned by the model,
 *  each member carrying its canonical name, aliases, gender and age. */
public class CastUpdate
{
    private List<CastMember> characters;

    public List<CastMember> getCharacters() { return characters; }
    public void setCharacters(List<CastMember> characters) { this.characters = characters; }
}
