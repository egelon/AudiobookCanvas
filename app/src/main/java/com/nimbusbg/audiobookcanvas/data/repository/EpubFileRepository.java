package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import org.jsoup.Jsoup;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

public class EpubFileRepository extends BaseDocumentRepository
{
    private static final String ENCRYPTION_ENTRY = "META-INF/encryption.xml";

    public EpubFileRepository(Application application)
    {
        super(application);
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException
    {
        Map<String, String> htmlByName = new TreeMap<>();

        try (ZipInputStream zip = new ZipInputStream(in))
        {
            ZipEntry entry;
            byte[] chunk = new byte[8192];
            while ((entry = zip.getNextEntry()) != null)
            {
                String name = entry.getName();
                if (ENCRYPTION_ENTRY.equalsIgnoreCase(name))
                {
                    throw new DrmProtectedException("EPUB contains META-INF/encryption.xml");
                }
                String lower = name.toLowerCase();
                if (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm"))
                {
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    int read;
                    while ((read = zip.read(chunk)) != -1)
                    {
                        buffer.write(chunk, 0, read);
                    }
                    htmlByName.put(name, new String(buffer.toByteArray(), StandardCharsets.UTF_8));
                }
            }
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read EPUB archive", e);
        }

        StringBuilder out = new StringBuilder();
        for (String html : htmlByName.values())
        {
            String text = Jsoup.parse(html).text();
            if (!text.isEmpty())
            {
                out.append(text).append("\n");
            }
        }

        if (out.length() == 0)
        {
            throw new ExtractionException("No readable text found in EPUB");
        }
        return out.toString();
    }
}
