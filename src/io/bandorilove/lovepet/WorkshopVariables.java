package io.bandorilove.lovepet;

import android.util.Log;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Iterator;

final class WorkshopVariables {
    private static final int MAX_BYTES = 256 * 1024;
    private static final String STATE_FILE = "workshop-variables.json";

    private WorkshopVariables() {}

    private static JSONObject read(Path file) {
        try {
            if (Files.size(file) <= MAX_BYTES) return new JSONObject(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        } catch (IOException | JSONException ignored) {}
        return new JSONObject();
    }

    static String read(File folder) {
        return read(new File(folder, STATE_FILE).toPath()).toString();
    }

    static synchronized void update(File folder, String scope, String delta) {
        if (scope == null || scope.length() > 1024 || delta == null || delta.length() > MAX_BYTES) return;
        Path directory = folder.toPath();
        Path file = directory.resolve(STATE_FILE);
        try (FileChannel channel = FileChannel.open(directory.resolve("workshop-variables.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            JSONObject changes = new JSONObject(delta);
            if (changes.length() == 0 || changes.length() > 128) return;
            JSONObject state = read(file);
            JSONObject variables = state.optJSONObject(scope);
            if (variables == null) variables = new JSONObject();
            boolean changed = false;
            for (Iterator<String> names = changes.keys(); names.hasNext();) {
                String name = names.next();
                Object value = changes.get(name);
                if (name.isEmpty() || name.length() > 256 || !(value instanceof Number)
                        || !Double.isFinite(((Number) value).doubleValue())) continue;
                if (variables.optDouble(name) == ((Number) value).doubleValue()) continue;
                variables.put(name, value);
                changed = true;
            }
            if (!changed) return;
            state.put(scope, variables);
            byte[] bytes = state.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_BYTES) return;
            Path pending = Files.createTempFile(directory, "workshop-variables-", ".tmp");
            try {
                Files.write(pending, bytes);
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        } catch (IOException | JSONException error) {
            Log.w("BandoriLovePet", "Cannot save workshop variables", error);
        }
    }
}
