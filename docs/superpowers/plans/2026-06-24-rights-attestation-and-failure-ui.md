# Rights Attestation & Ingestion Failure UI Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the legal rights-attestation gate before a user can create/import a project, and replace the silent ingestion failure paths (DRM-protected / unsupported / unreadable files) — which currently leave the chunking screen hung on "loading…" — with a visible message + recovery.

**Architecture:** A tiny `RightsAttestationStore` (versioned SharedPreferences flag) records one-time acceptance of the rights/indemnification terms; `ProjectListFragment` gates the "add project" FAB behind an attestation `AlertDialog` until accepted. For failures, `TextChunkingViewModel` exposes a one-shot `ImportError` `LiveData` (set in its existing `OnDrmProtected`/`OnExtractionError` callbacks); `TextChunkingFragment` observes it, shows a message, deletes the half-made project (the same `cleanupProject` path the back button uses), and navigates back.

**Tech Stack:** Java 11, Android (minSdk 29 / compileSdk 33), AndroidX (AppCompat `AlertDialog`, Preference, Lifecycle LiveData), JUnit4 + Robolectric.

## Prerequisites (cross-workstream dependency)

Builds on the **Multi-Format Document Ingestion feature** (`feature/multi-format-ingestion`): the failure-UI enhances that feature's `TextChunkingViewModel.OnDrmProtected()` / `OnExtractionError(Exception)` callbacks (which today only `Log.d` and reset the `chunkingStarted` guard) and the `DocumentImportRepository` routing that surfaces "unsupported format" as an `OnExtractionError`. Branch this work off `feature/multi-format-ingestion`.

## Global Constraints

- `sourceCompatibility`/`targetCompatibility` = Java 11; `minSdk 29`, `compileSdk 33`, `targetSdk 33`.
- Build JDK is the **Android Studio JDK 21**, not PATH java. Prefix every Gradle command with `JAVA_HOME='/f/Programs/Android Studio/jbr'`.
- Compile check: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
- Unit tests: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
- Robolectric (`org.robolectric:robolectric:4.11.1`) + `androidx.test:core` are already test dependencies (added by the ingestion feature). Use `@RunWith(RobolectricTestRunner.class) @Config(sdk = 33)`.
- Follow existing conventions: SharedPreferences via `PreferenceManager.getDefaultSharedPreferences`; Fragments use view binding and observe `LiveData` on `getViewLifecycleOwner()`; the codebase has no existing `AlertDialog` — use `androidx.appcompat.app.AlertDialog.Builder`.
- **The attestation copy is placeholder legal text and MUST be reviewed by counsel before release.** It is modeled on the ElevenLabs §3a rights-warranty + ACX-style indemnification discussed for this product, but it is not legal advice.
- Base package: `com.nimbusbg.audiobookcanvas`.
- Commit after every task; end commit messages with:
  `Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>`
- Work on a feature branch off `feature/multi-format-ingestion` (e.g. `feature/rights-attestation-failure-ui`).

**Out of scope (separate work):** a full Terms-of-Service / privacy-policy screen and a reactive DMCA/takedown endpoint (server-side, belongs with the Backend plan); per-file (vs one-time) attestation; localization of the legal copy.

---

### Task 1: `RightsAttestationStore`

**Files:**
- Create: `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/RightsAttestationStore.java`
- Test: `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/RightsAttestationStoreTest.java`

**Interfaces:**
- Produces: `class RightsAttestationStore`:
  - `RightsAttestationStore(Application application)`
  - `boolean isAccepted()` — true iff the stored accepted-version ≥ `CURRENT_VERSION`
  - `void markAccepted()` — records `CURRENT_VERSION`
  - `static final int CURRENT_VERSION = 1`

> Versioned (not a plain boolean) so a future change to the attestation terms can bump `CURRENT_VERSION` and re-prompt everyone.

- [ ] **Step 1: Write the failing test**

Create `app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/RightsAttestationStoreTest.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Application;

import androidx.test.core.app.ApplicationProvider;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class RightsAttestationStoreTest {

    @Test
    public void defaultsToNotAccepted() {
        Application app = ApplicationProvider.getApplicationContext();
        assertFalse(new RightsAttestationStore(app).isAccepted());
    }

    @Test
    public void markAccepted_persistsAcrossInstances() {
        Application app = ApplicationProvider.getApplicationContext();
        new RightsAttestationStore(app).markAccepted();
        // A fresh instance reads the same SharedPreferences.
        assertTrue(new RightsAttestationStore(app).isAccepted());
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*RightsAttestationStoreTest" --console=plain`
Expected: FAIL — `RightsAttestationStore` does not exist.

- [ ] **Step 3: Create `RightsAttestationStore`**

Create `app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/RightsAttestationStore.java`:

```java
package com.nimbusbg.audiobookcanvas.data.repository;

import android.app.Application;
import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

/**
 * Records one-time acceptance of the rights/indemnification attestation.
 * Versioned so a future change to the terms can re-prompt by bumping CURRENT_VERSION.
 */
public class RightsAttestationStore
{
    public static final int CURRENT_VERSION = 1;
    private static final String KEY_ACCEPTED_VERSION = "rights_attestation_accepted_version";

    private final SharedPreferences preferences;

    public RightsAttestationStore(Application application)
    {
        this.preferences = PreferenceManager.getDefaultSharedPreferences(application.getApplicationContext());
    }

    public boolean isAccepted()
    {
        return preferences.getInt(KEY_ACCEPTED_VERSION, 0) >= CURRENT_VERSION;
    }

    public void markAccepted()
    {
        preferences.edit().putInt(KEY_ACCEPTED_VERSION, CURRENT_VERSION).apply();
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --tests "*RightsAttestationStoreTest" --console=plain`
Expected: PASS (2 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/data/repository/RightsAttestationStore.java \
  app/src/test/java/com/nimbusbg/audiobookcanvas/data/repository/RightsAttestationStoreTest.java
git commit -m "feat: add RightsAttestationStore (versioned acceptance flag)

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 2: Attestation strings + gate the "add project" FAB

**Files:**
- Modify: `app/src/main/res/values/strings.xml` (attestation copy)
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/views/ProjectListFragment.java`

**Interfaces:**
- Consumes: `RightsAttestationStore` (Task 1).
- Produces: the FAB navigates to `actionProjectAdded` only after attestation is accepted; otherwise an `AlertDialog` is shown and acceptance is recorded on "I Agree".

- [ ] **Step 1: Add the attestation strings**

In `app/src/main/res/values/strings.xml`, add:

```xml
    <string name="rights_attestation_title">Before you import</string>
    <string name="rights_attestation_message">You may import only content you own or have the legal right to convert to audio.\n\nBy tapping \"I Agree\" you confirm that:\n• you hold all rights necessary to import and narrate this content;\n• you will keep generated audio for personal, non-commercial use unless you separately hold distribution rights; and\n• you are solely responsible for what you import and will indemnify the app against claims arising from it.\n\nThe app does not review imported content.</string>
    <string name="rights_attestation_agree">I Agree</string>
    <string name="rights_attestation_cancel">Cancel</string>
```

> Placeholder legal copy — must be reviewed by counsel before release (see Global Constraints).

- [ ] **Step 2: Add the imports to `ProjectListFragment`**

In `ProjectListFragment.java`, add:

```java
import androidx.appcompat.app.AlertDialog;

import com.nimbusbg.audiobookcanvas.data.repository.RightsAttestationStore;
```

- [ ] **Step 3: Gate the FAB and add the dialog**

In `ProjectListFragment.java`, replace the FAB click listener (the `binding.fabAddProject.setOnClickListener(...)` block, currently lines ~154–161) with:

```java
            binding.fabAddProject.setOnClickListener(new View.OnClickListener()
            {
                @Override
                public void onClick(View view)
                {
                    RightsAttestationStore attestationStore =
                            new RightsAttestationStore(requireActivity().getApplication());
                    if (attestationStore.isAccepted())
                    {
                        Navigation.findNavController(getView()).navigate(R.id.actionProjectAdded);
                    }
                    else
                    {
                        showRightsAttestationDialog(attestationStore);
                    }
                }
            });
```

Then add this method to the fragment (e.g. directly after `onViewCreated`):

```java
    private void showRightsAttestationDialog(RightsAttestationStore attestationStore)
    {
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.rights_attestation_title)
                .setMessage(R.string.rights_attestation_message)
                .setCancelable(true)
                .setPositiveButton(R.string.rights_attestation_agree, (dialog, which) -> {
                    attestationStore.markAccepted();
                    if (getView() != null)
                    {
                        Navigation.findNavController(getView()).navigate(R.id.actionProjectAdded);
                    }
                })
                .setNegativeButton(R.string.rights_attestation_cancel, (dialog, which) -> dialog.dismiss())
                .show();
    }
```

- [ ] **Step 4: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/res/values/strings.xml \
  app/src/main/java/com/nimbusbg/audiobookcanvas/views/ProjectListFragment.java
git commit -m "feat: gate project creation behind a rights-attestation dialog

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 3: Expose an `ImportError` signal from `TextChunkingViewModel`

**Files:**
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/TextChunkingViewModel.java`

**Interfaces:**
- Produces:
  - nested `enum TextChunkingViewModel.ImportError { DRM_PROTECTED, EXTRACTION_FAILED }`
  - `LiveData<ImportError> getImportError()`
  - `void clearImportError()`
  - The existing `OnDrmProtected()` / `OnExtractionError(Exception)` callbacks now post `DRM_PROTECTED` / `EXTRACTION_FAILED` respectively (in addition to the existing log + `chunkingStarted = false`).

- [ ] **Step 1: Add the `MutableLiveData` import**

In `TextChunkingViewModel.java`, add to the imports (next to `androidx.lifecycle.LiveData`):

```java
import androidx.lifecycle.MutableLiveData;
```

- [ ] **Step 2: Add the enum + field + accessors**

In `TextChunkingViewModel.java`, add the nested enum and field near the other fields (after the `gptApiRepository` field declaration):

```java
    /** One-shot signal that document import failed, so the UI can recover. */
    public enum ImportError { DRM_PROTECTED, EXTRACTION_FAILED }

    private final MutableLiveData<ImportError> importError = new MutableLiveData<>();

    public LiveData<ImportError> getImportError()
    {
        return importError;
    }

    public void clearImportError()
    {
        importError.setValue(null);
    }
```

- [ ] **Step 3: Post the error in the existing failure callbacks**

In `TextChunkingViewModel.getTextFileLanguage()`, update the two failure callbacks of the `DocumentExtractionListener` to post the signal (keep the existing `chunkingStarted = false` and the log):

```java
            @Override
            public void OnDrmProtected()
            {
                chunkingStarted = false;
                Log.d("TextChunkingViewModel", "Selected file is DRM-protected and cannot be imported");
                importError.postValue(ImportError.DRM_PROTECTED);
            }

            @Override
            public void OnExtractionError(Exception e)
            {
                chunkingStarted = false;
                Log.d("TextChunkingViewModel", "Text extraction failed: " + e.getMessage());
                importError.postValue(ImportError.EXTRACTION_FAILED);
            }
```

- [ ] **Step 4: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/nimbusbg/audiobookcanvas/viewmodels/TextChunkingViewModel.java
git commit -m "feat: expose ImportError LiveData from TextChunkingViewModel

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

### Task 4: Surface the failure in `TextChunkingFragment` and recover

**Files:**
- Modify: `app/src/main/res/values/strings.xml` (failure messages)
- Modify: `app/src/main/java/com/nimbusbg/audiobookcanvas/views/TextChunkingFragment.java`

**Interfaces:**
- Consumes: `TextChunkingViewModel.getImportError()` / `clearImportError()` / `ImportError` (Task 3); the existing `cleanupProject(...)` + `R.id.actionStopTextChunking` (back-navigation) path.

- [ ] **Step 1: Add the failure-message strings**

In `app/src/main/res/values/strings.xml`, add:

```xml
    <string name="import_error_drm">This file is copy-protected (DRM) and can\'t be imported. Try a file you own the rights to, in an unprotected format.</string>
    <string name="import_error_failed">This file couldn\'t be imported. It may be an unsupported or damaged format (supported: PDF, EPUB, DOCX, TXT).</string>
```

- [ ] **Step 2: Add imports**

In `TextChunkingFragment.java`, add:

```java
import android.widget.Toast;
```

(`TextChunkingViewModel` is already imported; reference the nested enum as `TextChunkingViewModel.ImportError`.)

- [ ] **Step 3: Observe the import error and recover**

In `TextChunkingFragment.onViewCreated`, after the existing `getTextBlocksByProjectId(...).observe(...)` block (and before the method's closing brace), add an observer. It reuses the `final NavController navController` captured earlier in the method and mirrors the back-press `cleanupProject` → `actionStopTextChunking` recovery:

```java
        textChunkingViewModel.getImportError().observe(getViewLifecycleOwner(), new Observer<TextChunkingViewModel.ImportError>()
        {
            @Override
            public void onChanged(TextChunkingViewModel.ImportError error)
            {
                if (error == null)
                {
                    return;
                }
                int messageRes = error == TextChunkingViewModel.ImportError.DRM_PROTECTED
                        ? R.string.import_error_drm
                        : R.string.import_error_failed;
                Toast.makeText(requireContext(), messageRes, Toast.LENGTH_LONG).show();

                // Consume the one-shot signal so a rotation re-delivery does not re-fire.
                textChunkingViewModel.clearImportError();

                // Delete the half-made project and return to the list — the same
                // recovery the back button performs.
                textChunkingViewModel.cleanupProject(() -> {
                    if (!isAdded())
                    {
                        return;
                    }
                    requireActivity().runOnUiThread(() -> {
                        if (isAdded() && getView() != null)
                        {
                            navController.navigate(R.id.actionStopTextChunking);
                        }
                    });
                });
            }
        });
```

- [ ] **Step 4: Compile to verify**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:compileDebugJavaWithJavac --console=plain`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Run the full unit-test suite**

Run: `JAVA_HOME='/f/Programs/Android Studio/jbr' ./gradlew :app:testDebugUnitTest --console=plain`
Expected: PASS — `RightsAttestationStoreTest` plus all prior ingestion-feature suites.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/res/values/strings.xml \
  app/src/main/java/com/nimbusbg/audiobookcanvas/views/TextChunkingFragment.java
git commit -m "feat: show a message and recover when document import fails

Co-Authored-By: Claude Opus 4.8 (1M context) <noreply@anthropic.com>"
```

---

## Manual verification (after Task 4)

On a device/emulator:
1. **Fresh install → tap the add-project FAB** → the rights-attestation dialog appears. Tap **Cancel** → stays on the list, no project created. Tap the FAB again → dialog appears again. Tap **I Agree** → proceeds to New Project. Tap the FAB once more → goes straight to New Project (no dialog; acceptance persisted).
2. **Import a DRM-protected EPUB** (or password-protected PDF) → instead of a hung "loading…" screen, a DRM message toast appears and the app returns to the project list; the half-made project is gone.
3. **Import an unsupported file** (e.g. `.mobi`) and **a damaged/empty file** → the generic "couldn't be imported" message appears and the app recovers to the list.
4. **Import a valid PDF/EPUB/DOCX/TXT** → proceeds normally (no error, no dialog beyond the one-time attestation).
5. Rotate the device on the loading screen during a failing import → the error fires once and recovers; no double-navigation or crash.

---

## Self-Review

**1. Spec coverage** — Rights attestation gate before import ✅ (Tasks 1–2: versioned store + FAB-gated dialog with indemnification copy). Deferred ingestion failure-UI ✅ (Tasks 3–4: `ImportError` LiveData set in the existing DRM/extraction callbacks; Fragment shows a message, deletes the half-made project, navigates back — closing the hung-loading-screen gap from the ingestion review). Out-of-scope items (full ToS screen, server takedown, per-file attestation, localization) are called out.

**2. Placeholder scan** — No "TBD"/"handle errors"/"similar to". Every code step shows complete code; the legal copy is explicitly flagged as placeholder-pending-counsel rather than left vague.

**3. Type consistency** — `RightsAttestationStore.isAccepted()`/`markAccepted()`/`CURRENT_VERSION` match between the class, its test, and the `ProjectListFragment` call site. `TextChunkingViewModel.ImportError` (nested enum) and `getImportError()`/`clearImportError()` match between the ViewModel (Task 3) and the Fragment observer (Task 4). The Fragment reuses the existing `cleanupProject(DeletedItemListener)` + `R.id.actionStopTextChunking` proven in the back-press handler. String ids (`rights_attestation_*`, `import_error_*`) are defined in Tasks 2/4 and referenced in the same/later tasks.

**4. Rotation safety** — the `ImportError` signal is consumed via `clearImportError()` immediately on handling, and the observer guards `error == null`, so a post-rotation re-delivery does not re-fire; this mirrors the existing one-shot-guard conventions in these classes.

---

## Execution Handoff

Plan complete and saved to `docs/superpowers/plans/2026-06-24-rights-attestation-and-failure-ui.md`. Two execution options:

**1. Subagent-Driven (recommended)** — I dispatch a fresh subagent per task, review between tasks, fast iteration.

**2. Inline Execution** — Execute tasks in this session using executing-plans, batch execution with checkpoints.

Which approach?
