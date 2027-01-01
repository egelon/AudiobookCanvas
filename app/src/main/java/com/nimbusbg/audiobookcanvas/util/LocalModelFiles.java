package com.nimbusbg.audiobookcanvas.util;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The on-device analysis model's files ({@code *.gguf} in external {@code files/llm_models/}) and which one is
 * used. Settings offers every file here; the engine (debug builds: {@code LocalGemmaFactory}) loads
 * {@link #chosen}. A file gets here through Settings ({@code LocalModelRepository}) or {@code adb push}.
 *
 * <p>The rule ({@link #choose}, pure, JVM-tested): the file picked in Settings; without a pick (or when that
 * file is gone) the app's own pruned model ("dramaturg" in the name), then Google's QAT build of Gemma ("gemma"
 * and "qat": the build the PC lab scores), then any other Gemma, each first by name. A file with none of these
 * names is used only when it was picked.</p>
 *
 * <p>The same folder holds the model's add-ons ({@link ModelAddOn}), which are never offered as models:
 * {@link #addOns} are the ones that belong to the model in use.</p>
 */
public final class LocalModelFiles
{
    private static final String DIR_NAME = "llm_models";
    private static final String EXTENSION = ".gguf";

    private LocalModelFiles() { }

    /** Where the model files live, or null while the external storage is not available. */
    @Nullable
    public static File dir(Context ctx)
    {
        File root = ctx.getExternalFilesDir(null);
        return root == null ? null : new File(root, DIR_NAME);
    }

    /**
     * The model files in {@code dir}, by name. Add-ons, vision projectors (mmproj*) and draft heads (mtp*) are not
     * models.
     */
    @NonNull
    public static List<File> list(@Nullable File dir)
    {
        List<File> models = ggufs(dir);
        models.removeIf(f -> ModelAddOn.read(f) != null);
        return models;
    }

    /** The add-ons of {@code model} on this phone: the chain's name of a pass → the file used for it. */
    @NonNull
    public static Map<String, File> addOns(Context ctx, @Nullable File model)
    {
        return ModelAddOn.forModel(ggufs(dir(ctx)), model);
    }

    private static List<File> ggufs(@Nullable File dir)
    {
        File[] found = dir == null ? null : dir.listFiles((d, name) ->
        {
            String n = name.toLowerCase(Locale.ROOT);
            return n.endsWith(EXTENSION) && !n.startsWith("mmproj") && !n.startsWith("mtp");
        });
        if (found == null) { return new ArrayList<>(); }
        Arrays.sort(found);
        return new ArrayList<>(Arrays.asList(found));
    }

    /** The file the engine uses now, or null when there is none. */
    @Nullable
    public static File chosen(Context ctx)
    {
        return choose(list(dir(ctx)), LlmProviderPreferences.getLocalModel(ctx));
    }

    /** Pure: the rule of the class comment. {@code picked} = the stored file name, null / empty = no pick. */
    @Nullable
    static File choose(@NonNull List<File> files, @Nullable String picked)
    {
        for (File f : files)
        {
            if (f.getName().equals(picked)) { return f; }
        }
        for (String[] words : new String[][]{{"dramaturg"}, {"gemma", "qat"}, {"gemma"}})
        {
            for (File f : files)
            {
                String name = f.getName().toLowerCase(Locale.ROOT);
                if (Arrays.stream(words).allMatch(name::contains)) { return f; }
            }
        }
        return null;
    }

    /**
     * Pure: the name a picked document is stored under. No path parts or characters a file system refuses, and
     * always {@code .gguf} at the end (some browsers add their own ending to a download).
     */
    @NonNull
    public static String fileNameFor(@Nullable String displayName)
    {
        String name = displayName == null ? "" : displayName.substring(displayName.lastIndexOf('/') + 1);
        name = name.replaceAll("[\\\\:*?\"<>|\\p{Cntrl}]", "_").trim();
        int end = name.toLowerCase(Locale.ROOT).indexOf(EXTENSION);
        String stem = end >= 0 ? name.substring(0, end) : name;
        return (stem.isEmpty() ? "model" : stem) + EXTENSION;
    }
}
