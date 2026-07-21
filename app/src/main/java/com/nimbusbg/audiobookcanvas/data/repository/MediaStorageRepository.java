package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.ContentValues;
import android.content.Context;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import com.nimbusbg.audiobookcanvas.data.local.entities.TextBlock;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public class MediaStorageRepository
{
    Context context;
    
    public MediaStorageRepository(Application application)
    {
        this.context = application.getApplicationContext();
    }
    
    public File getAppDirectory()
    {
        return context.getExternalFilesDir(null);
    }
    
    public File makeFolderInAppStorage(String childFolder)
    {
        String newFolderPath = getAppDirectory().getAbsolutePath() + File.separator + childFolder;
        // Create the temporary folder if it doesn't exist
        File newFolder = new File(newFolderPath);
        if (!newFolder.exists())
        {
            newFolder.mkdirs();
        }
        return newFolder;
    }
    
    public File createChild(String root, String child)
    {
        File newChild = new File(root, child);
        if (!newChild.getParentFile().exists())
        {
            newChild.getParentFile().mkdirs(); // Make sure the directory exists
        }
        return newChild;
    }
    
    public File getAudioFile(String folderName, String fileName)
    {
        File folder = new File(folderName);
        if (!folder.exists())
        {
            Log.v("MediaStorageRepository", "Couldn't find folder " + folderName);
            return null;
        }
        return new File(folder, fileName);
    }
    
    /**
     * The per-line clips of block {@code id} in {@code tmpFolder}, in line order — the
     * exact set the stitch concatenates. Matches STRICTLY on the canonical per-line name
     * {@code textBlock_<id>_Line_<n><fileType>} (decoded by
     * {@link TextBlock#parseLineAudioIndex}) and sorts by the parsed line index {@code n}.
     */
    public List<File> getMatchingFilesForId(File tmpFolder, int id, String fileType)
    {
        return filterAndSortLineClips(tmpFolder.listFiles(), id, fileType);
    }

    /**
     * Pure core of {@link #getMatchingFilesForId} (package-visible for JVM tests): keep
     * ONLY canonical per-line clips of block {@code id}, ordered by their line index.
     *
     * <p>Strict on purpose. The old digit-containment match ({@code name.contains(id)})
     * pulled foreign files into the stitch: a stale intermediate page
     * ({@code <projectID>_textBlock_<i>.mp3} left in the folder after a previous bake) and
     * other blocks' clips whose id merely contains the digits (block 3 matched
     * {@code textBlock_13_Line_2.mp3} and {@code textBlock_31_Line_0.mp3}) — corrupting a
     * re-bake's page audio. The old sort (all digits in the name concatenated) is replaced
     * by the parsed line index.</p>
     */
    static List<File> filterAndSortLineClips(File[] allFiles, final int id, String fileType)
    {
        List<File> matchingFiles = new ArrayList<>();
        if (allFiles == null)
        {
            return matchingFiles;
        }
        for (File file : allFiles)
        {
            if (file == null || !file.isFile())
            {
                continue;
            }
            String name = file.getName();
            if (name.endsWith(fileType) && TextBlock.parseLineAudioIndex(id, name) >= 0)
            {
                matchingFiles.add(file);
            }
        }
        Collections.sort(matchingFiles, new Comparator<File>()
        {
            @Override
            public int compare(File file1, File file2)
            {
                return Integer.compare(
                        TextBlock.parseLineAudioIndex(id, file1.getName()),
                        TextBlock.parseLineAudioIndex(id, file2.getName()));
            }
        });
        return matchingFiles;
    }
    
    public void deleteFiles(List<File> files)
    {
        for (File file : files)
        {
            if (file.delete())
            {
                Log.d("TTS_REPOSITORY", "Deleted: " + file.getPath());
            }
            else
            {
                Log.e("TTS_REPOSITORY", "Failed to delete: " + file.getPath());
            }
        }
    }
    
    public void moveFileToMusicDirectory(File outputFile, String relativePath) throws IOException
    {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, outputFile.getName());
        values.put(MediaStore.MediaColumns.MIME_TYPE, "audio/*");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + File.separator + relativePath);
        
        Uri uri = context.getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values);
        if (uri != null)
        {
            try (OutputStream outputStream = context.getContentResolver().openOutputStream(uri);
                 FileInputStream inputStream = new FileInputStream(outputFile))
            {
                if (outputStream != null)
                {
                    byte[] buffer = new byte[1024];
                    int length;
                    while ((length = inputStream.read(buffer)) > 0)
                    {
                        outputStream.write(buffer, 0, length);
                    }
                    outputStream.flush();
                }
            }
            
            // Verify if you want to delete the original file after moving it
            if (outputFile.delete())
            {
                Log.d("MediaStorageRepository", "Original output file deleted.");
            }
        }
        else
        {
            IOException ex = new IOException("Failed to insert MediaStore entry for the output file.");
            Log.e("MediaStorageRepository", "Error: " + ex.getMessage());
            throw ex;
        }
    }
    
    public File copyResourceToFile(int resourceId, String fileName)
    {
        Resources resources = context.getResources();
        InputStream inputStream = resources.openRawResource(resourceId);
        File outputFile = new File(context.getFilesDir(), fileName);
        
        try (OutputStream outputStream = new FileOutputStream(outputFile))
        {
            byte[] buffer = new byte[1024];
            int length;
            while ((length = inputStream.read(buffer)) > 0)
            {
                outputStream.write(buffer, 0, length);
            }
        }
        catch (FileNotFoundException e)
        {
            Log.e("MediaStorageRepository", "Error: " + e.getMessage());
        }
        catch (IOException e)
        {
            Log.e("MediaStorageRepository", "Error: " + e.getMessage());
        }
        finally
        {
            try
            {
                inputStream.close();
            }
            catch (IOException e)
            {
                Log.e("MediaStorageRepository", "Error: " + e.getMessage());
            }
        }
        
        return outputFile;
    }
}
