package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import com.nimbusbg.audiobookcanvas.data.listeners.FileOperationListener;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class GetSanitisedChunksStringTest {

    @Test
    public void getSanitisedChunks_fromString_producesChunks() throws Exception {
        TextFileRepository repo = new TextFileRepository(ApplicationProvider.getApplicationContext());
        repo.setDialogueStartChar('—');
        repo.setDialogueEndChar('—');
        final AtomicReference<ArrayList<String>> chunks = new AtomicReference<>();
        final AtomicReference<Boolean> loaded = new AtomicReference<>(false);
        final CountDownLatch latch = new CountDownLatch(1);
        repo.GetSanitisedChunks("First sentence. Second sentence. Third sentence.", new FileOperationListener() {
            @Override public void OnFileLoaded(String data) { loaded.set(true); }
            @Override public void OnFileChunked(ArrayList<String> c, ArrayList<String> paragraphStarts) { chunks.set(c); latch.countDown(); }
            @Override public void OnChunkingStopped() { latch.countDown(); }
        });
        assertTrue(latch.await(5, TimeUnit.SECONDS));
        assertTrue(loaded.get());
        assertFalse(chunks.get().isEmpty());
    }
}
