package com.nimbusbg.audiobookcanvas.data.network;

import java.util.List;

/** One consolidated cast member returned by the cast-update pass. */
public class CastMember
{
    private String canonical_name;
    private List<String> aliases;
    private String gender;
    private String age;

    public String getCanonical_name() { return canonical_name; }
    public void setCanonical_name(String canonical_name) { this.canonical_name = canonical_name; }
    public List<String> getAliases() { return aliases; }
    public void setAliases(List<String> aliases) { this.aliases = aliases; }
    public String getGender() { return gender; }
    public void setGender(String gender) { this.gender = gender; }
    public String getAge() { return age; }
    public void setAge(String age) { this.age = age; }
}
