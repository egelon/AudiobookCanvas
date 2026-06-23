package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class BaseDocumentRepositoryTest {

    static class EchoRepository extends BaseDocumentRepository {
        EchoRepository(Application application) { super(application); }
        @Override
        public String extractFromStream(InputStream in) throws ExtractionException, DrmProtectedException {
            try {
                byte[] bytes = new byte[in.available()];
                int read = in.read(bytes);
                String s = new String(bytes, 0, Math.max(read, 0), StandardCharsets.UTF_8);
                if (s.startsWith("DRM")) throw new DrmProtectedException("protected");
                return s;
            } catch (java.io.IOException e) {
                throw new ExtractionException("read failed", e);
            }
        }
    }

    @Test
    public void extractFromStream_returnsContent() throws Exception {
        EchoRepository repo = new EchoRepository(ApplicationProvider.getApplicationContext());
        InputStream in = new ByteArrayInputStream("hello body".getBytes(StandardCharsets.UTF_8));
        assertEquals("hello body", repo.extractFromStream(in));
    }

    @Test
    public void extractFromStream_drmMarker_throwsDrmProtected() {
        EchoRepository repo = new EchoRepository(ApplicationProvider.getApplicationContext());
        InputStream in = new ByteArrayInputStream("DRM payload".getBytes(StandardCharsets.UTF_8));
        boolean thrown = false;
        try { repo.extractFromStream(in); } catch (DrmProtectedException e) { thrown = true; }
        catch (ExtractionException e) { /* wrong type */ }
        assertTrue(thrown);
    }
}
