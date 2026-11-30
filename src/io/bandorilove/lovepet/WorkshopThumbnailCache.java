package io.bandorilove.lovepet;

import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;

final class WorkshopThumbnailCache {
    private static final long MAX_IMAGE_CACHE = 12L * 1024 * 1024;
    private static final Object LOCK = new Object();
    private final File directory;

    WorkshopThumbnailCache(File cacheDir) {
        directory = new File(cacheDir, "workshop-thumbnails");
    }

    byte[] read(String name, int maxBytes) {
        synchronized (LOCK) {
            File file = new File(directory, name);
            try (FileInputStream input = new AtomicFile(file).openRead()) {
                byte[] data = ModelStore.readBytes(input, maxBytes);
                file.setLastModified(System.currentTimeMillis());
                return data;
            } catch (IOException unavailable) {
                return null;
            }
        }
    }

    byte[] previousImage(String prefix, int maxBytes) {
        synchronized (LOCK) {
            File[] candidates = directory.listFiles((folder, name) ->
                    name.startsWith(prefix) && name.endsWith(".webp"));
            if (candidates == null || candidates.length == 0) return null;
            Arrays.sort(candidates, Comparator.comparingLong(File::lastModified).reversed());
            return read(candidates[0].getName(), maxBytes);
        }
    }

    void write(String name, byte[] data) {
        synchronized (LOCK) {
            if (!directory.isDirectory() && !directory.mkdirs()) return;
            AtomicFile file = new AtomicFile(new File(directory, name));
            try {
                FileOutputStream output = file.startWrite();
                try {
                    output.write(data);
                    file.finishWrite(output);
                } catch (IOException error) {
                    file.failWrite(output);
                    return;
                }
                if (name.endsWith(".webp")) trimImages();
            } catch (IOException unavailable) {
                // An unwritable cache must not prevent a downloaded image from displaying.
            }
        }
    }

    private void trimImages() {
        File[] images = directory.listFiles((folder, name) -> name.endsWith(".webp"));
        if (images == null) return;
        long total = 0;
        for (File image : images) total += image.length();
        if (total <= MAX_IMAGE_CACHE) return;
        Arrays.sort(images, Comparator.comparingLong(File::lastModified));
        for (File image : images) {
            if (total <= MAX_IMAGE_CACHE) break;
            long length = image.length();
            if (image.delete()) total -= length;
        }
    }
}
