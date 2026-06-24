package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class TxtFileRepository extends BaseDocumentRepository
{
    public TxtFileRepository(Application application)
    {
        super(application);
    }

    @Override
    public String extractFromStream(InputStream in) throws ExtractionException
    {
        try
        {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            while ((read = in.read(chunk)) != -1)
            {
                buffer.write(chunk, 0, read);
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
        catch (IOException e)
        {
            throw new ExtractionException("Failed to read text file", e);
        }
    }
}
