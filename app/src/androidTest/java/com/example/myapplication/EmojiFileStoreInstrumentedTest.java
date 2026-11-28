package com.example.myapplication;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;

import androidx.core.content.FileProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.example.myapplication.catalog.EmojiCatalog;
import com.example.myapplication.catalog.LocalEmojiCatalogRepository;

import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

@RunWith(AndroidJUnit4.class)
public class EmojiFileStoreInstrumentedTest {
    @Test
    public void smallJpegImportsAndPartialFailureKeepsSuccessfulImage() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        EmojiCatalog catalog = EmojiFileStore.getCatalog(context);
        SharedPreferences bookmarks = context.getSharedPreferences("emoji-selection", 0);
        String previousGallery = bookmarks.getString("gallery-id", null);
        String previousPack = bookmarks.getString("pack-id", null);
        File staging = new File(context.getCacheDir(), "emoji-import");
        Set<String> stagedBefore = fileNames(staging);
        TemporaryFolder sources = new TemporaryFolder(cacheEmojiDirectory(context));
        sources.create();
        EmojiCatalog.Pack pack = null;
        EmojiCatalog.Gallery secondGallery = null;
        File managedDirectory = null;
        try {
            pack = EmojiFileStore.createPacks(context,
                    Collections.singletonList(catalog.getGalleries().get(0).getId()),
                    Collections.singletonList("small-image-test-" + System.nanoTime())).get(0);
            secondGallery = EmojiFileStore.createGallery(context,
                    "shared-gallery-test-" + System.nanoTime());
            File valid = sources.newFile("small-338x267.jpg");
            writeJpeg(valid);
            byte[] original = readBytes(valid);
            File corrupt = sources.newFile("corrupt.jpg");
            try (FileOutputStream output = new FileOutputStream(corrupt)) {
                output.write(new byte[]{1, 2, 3, 4});
            }
            Uri validUri = uriFor(context, valid);
            EmojiFileStore.BatchImportResult result = EmojiFileStore.importImages(context,
                    Arrays.asList(validUri, validUri, uriFor(context, corrupt)), pack.getId());

            assertEquals(1, result.getImportedCount());
            assertEquals(1, result.getDuplicateCount());
            assertEquals(1, result.getFailures().size());
            EmojiFileStore.ImportFailure failure = result.getFailures().get(0);
            assertEquals(corrupt.getName(), failure.getDisplayName());
            assertTrue(failure.getReason().contains("请重新选择可读取的"));
            EmojiCatalog.Item item = result.getLastImported().getItem();
            assertEquals(valid.getName(), item.getName());
            assertEquals("image/jpeg", item.getMimeType());
            File managed = result.getLastImported().getFile();
            managedDirectory = managed.getParentFile();
            assertArrayEquals(original, readBytes(managed));
            assertEquals(Collections.singleton(managed.getName()), fileNames(managedDirectory));
            assertEquals(stagedBefore, fileNames(staging));

            LocalEmojiCatalogRepository.ImportResult duplicate =
                    EmojiFileStore.importFile(context, valid, valid.getName(), pack.getId());
            assertTrue(duplicate.isDuplicate());
            assertEquals(item.getId(), duplicate.getEmoji().getItem().getId());
            assertEquals(managed.getCanonicalFile(), duplicate.getEmoji().getFile().getCanonicalFile());
            assertEquals(Collections.singleton(managed.getName()), fileNames(managedDirectory));
            assertArrayEquals(original, readBytes(valid));

            EmojiFileStore.linkPacksToGallery(context, secondGallery.getId(),
                    Collections.singletonList(pack.getId()));
            EmojiSelectionStore.save(context, secondGallery.getId(), pack.getId());
            EmojiSelectionStore.Selection selection = EmojiSelectionStore.resolve(
                    context, EmojiFileStore.getCatalog(context));
            assertEquals(secondGallery.getId(), selection.getGallery().getId());
            assertEquals(pack.getId(), selection.getPack().getId());
            assertEquals(1, selection.getPack().getItems().size());
        } finally {
            EmojiSelectionStore.save(context, previousGallery, previousPack);
            sources.delete();
            if (pack != null) {
                EmojiFileStore.deletePack(context, pack.getId());
            }
            if (secondGallery != null) {
                EmojiFileStore.deleteGallery(context, secondGallery.getId());
            }
            if (managedDirectory != null && managedDirectory.exists()) {
                assertTrue(managedDirectory.delete());
            }
        }
        assertFalse(sources.getRoot().exists());
        assertEquals(stagedBefore, fileNames(staging));
    }

    @Test
    public void invalidDirectoryAuthorizationIsReported() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try {
            EmojiFileStore.listImageDocuments(context, Uri.parse("content://invalid/not-a-tree"));
            fail("Expected invalid tree authorization failure");
        } catch (EmojiFileStore.ImportException exception) {
            assertEquals(EmojiFileStore.Problem.INVALID_TREE, exception.problem);
            assertTrue(exception.getCause() instanceof IllegalArgumentException);
        }
        IOException wrapped = new IOException(new SecurityException("provider denied access"));
        EmojiFileStore.ImportException denied = EmojiFileStore.ImportException.from(
                "listImageDocuments", EmojiFileStore.Problem.DIRECTORY_IO, wrapped);
        assertEquals(EmojiFileStore.Problem.PERMISSION, denied.problem);
        assertEquals(wrapped, denied.getCause());
    }

    private static void writeJpeg(File file) throws IOException {
        Bitmap bitmap = Bitmap.createBitmap(338, 267, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.rgb(31, 145, 211));
        try (FileOutputStream output = new FileOutputStream(file)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output));
        } finally {
            bitmap.recycle();
        }
    }

    private static byte[] readBytes(File file) throws IOException {
        byte[] bytes = new byte[(int) file.length()];
        try (DataInputStream input = new DataInputStream(new FileInputStream(file))) {
            input.readFully(bytes);
        }
        return bytes;
    }

    private static Set<String> fileNames(File directory) {
        if (!directory.exists()) {
            return Collections.emptySet();
        }
        String[] names = directory.list();
        assertNotNull(names);
        return new HashSet<>(Arrays.asList(names));
    }

    private static File cacheEmojiDirectory(Context context) throws IOException {
        File directory = new File(context.getCacheDir(), "emoji");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IOException("Cannot create test cache directory");
        }
        return directory;
    }

    private static Uri uriFor(Context context, File file) {
        return FileProvider.getUriForFile(
                context, context.getPackageName() + ".fileprovider", file);
    }
}
