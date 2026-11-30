package io.bandorilove.lovepet;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

// File-backed state shared by the app and its desktop process.
final class DesktopState {
    private DesktopState() {}

    static String read(Context context, String key) {
        try {
            byte[] value = Files.readAllBytes(setting(context, key).toPath());
            return new String(value, StandardCharsets.UTF_8);
        } catch (IOException absent) {
            return null;
        }
    }

    static boolean write(Context context, String key, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 512 * 1024) return false;
        File file = setting(context, key);
        File pending = null;
        try {
            Files.createDirectories(file.getParentFile().toPath());
            pending = File.createTempFile("value-", ".tmp", file.getParentFile());
            try (FileOutputStream stream = new FileOutputStream(pending)) { stream.write(bytes); }
            if (!pending.renameTo(file)) throw new IOException("Could not publish setting");
            return true;
        } catch (IOException error) {
            Log.w("BandoriLovePet", "Cannot save desktop setting", error);
            return false;
        } finally {
            if (pending != null) pending.delete();
        }
    }

    private static File setting(Context context, String key) {
        return new File(new File(context.getFilesDir(), "desktop-settings"), key.replace(':', '.'));
    }

    static void remove(Context context, String key) { setting(context, key).delete(); }

    static String[] legacyPerformanceRoles(Context context) {
        String prefix = "performances.";
        String[] files = setting(context, "active").getParentFile().list((dir, name) ->
                name.startsWith(prefix) && name.substring(prefix.length()).matches("[A-Za-z0-9_-]{1,80}"));
        if (files == null) return new String[0];
        for (int i = 0; i < files.length; i++) files[i] = files[i].substring(prefix.length());
        return files;
    }

    static File media(Context context, String name) {
        return new File(new File(context.getFilesDir(), "desktop-media"), name);
    }
}
