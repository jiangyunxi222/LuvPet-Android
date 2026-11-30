package io.bandorilove.lovepet;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class ModelStore {
    static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;
    static final int JSON_LIMIT = 12 * 1024 * 1024;
    static final Set<String> RUNTIME = Set.of("live2d.min.js", "live2dcubismcore.min.js");
    static final Set<String> MEDIA = Set.of("moc", "moc3", "json", "mtn", "skel", "atlas",
        "png", "jpg", "jpeg", "webp", "wav", "mp3", "ogg", "m4a", "flac");
    private final Context context;
    private final File models;
    private final android.content.SharedPreferences prefs;

    ModelStore(Context context) {
        this.context = context;
        models = new File(context.getFilesDir(), "models");
        prefs = context.getSharedPreferences("models", Context.MODE_PRIVATE);
    }

    File active() {
        String name = DesktopRuntime.isDesktop() ? DesktopState.read(context, "active") : null;
        if (name == null) name = prefs.getString("active", "");
        return model(name);
    }

    File model(String id) {
        File folder = savedFolder(id);
        return folder != null && new File(folder, "session.json").isFile() ? folder : null;
    }

    File recordedModel(String id) {
        return prefs.contains("saved:" + id) ? model(id) : null;
    }

    synchronized File recordedCover(String id) throws IOException {
        File folder = recordedModel(id);
        return folder == null ? null : WorkshopPackage.thumbnail(folder);
    }

    String archiveExtension(File model) {
        try {
            String source = new JSONObject(prefs.getString("saved:" + model.getName(), "{}"))
                    .optString("sourceName");
            String format = extension(source);
            return Set.of("zip", "lpk", "wpk", "json").contains(format) ? format.toUpperCase(Locale.ROOT) : "";
        } catch (JSONException ignored) {
            return "";
        }
    }

    private File savedFolder(String id) {
        return id.matches("[0-9a-f-]{36}") ? new File(models, id) : null;
    }

    private File performanceFile(File model) {
        return new File(model, PortableConfig.PERFORMANCES);
    }

    synchronized String performances(String id, String role) {
        File folder = model(id);
        if (folder == null) return null;
        File file = performanceFile(folder);
        if (!file.isFile()) file = new File(folder, "performances.json");
        try (InputStream input = new FileInputStream(file)) {
            return new String(readBytes(input, 512 * 1024), StandardCharsets.UTF_8);
        } catch (FileNotFoundException absent) {
            return role.matches("[A-Za-z0-9_-]{1,80}") ? DesktopState.read(context, "performances:" + role) : null;
        } catch (IOException error) {
            Log.w("BandoriLovePet", "Cannot read model performances", error);
            return null;
        }
    }

    synchronized boolean setPerformances(String id, String value) {
        File folder = model(id);
        return folder != null && (prefs.contains("saved:" + id) || id.equals(prefs.getString("active", "")))
                && writePerformances(folder, value);
    }

    private boolean writePerformances(File folder, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 512 * 1024) return false;
        return writeTextAtomically(performanceFile(folder), value);
    }

    private static boolean writeTextAtomically(File path, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        AtomicFile file = new AtomicFile(path);
        FileOutputStream output = null;
        try {
            mkdir(path.getParentFile());
            output = file.startWrite();
            output.write(bytes);
            file.finishWrite(output);
            return true;
        } catch (IOException error) {
            if (output != null) file.failWrite(output);
            Log.w("BandoriLovePet", "Cannot save model configuration", error);
            return false;
        }
    }

    synchronized void addVoice(String id, Uri uri, String caption) throws Exception {
        File folder = recordedModel(id);
        if (folder == null) throw new IOException("请先选择一个已导入的模型");
        JSONObject session = savedSession(folder);
        if (session.optBoolean("limited")) throw new IOException("当前模型没有可用工作台");
        JSONObject catalog = session.getJSONObject("catalog");
        JSONArray voices = catalog.optJSONArray("voices");
        if (voices == null) {
            voices = new JSONArray();
            catalog.put("voices", voices);
        }
        int voiceId = 0;
        for (int i = 0; i < voices.length(); i++) voiceId = Math.max(voiceId, voices.getJSONObject(i).getInt("id") + 1);
        String sourceName = documentName(uri);
        String title = sourceName.isBlank() ? "自定义语音" : sourceName.replaceFirst("\\.[^.]+$", "");
        String token = UUID.randomUUID().toString();
        File temp = new File(folder, PortableConfig.VOICES + token + ".pending");
        File voice = null;
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("无法打开音频");
                copy(input, temp, WallpaperMedia.MAX_BYTES, null);
            }
            String extension;
            try (InputStream input = new FileInputStream(temp)) {
                byte[] header = new byte[16];
                int count = input.read(header);
                extension = ViewerPackage.suffix(header, count, "sound");
            }
            String relative = PortableConfig.VOICES + token + extension;
            voice = new File(folder, relative);
            if (!temp.renameTo(voice)) throw new IOException("无法保存语音文件");
            voices.put(new JSONObject().put("id", voiceId).put("flag", "user-voice-" + token)
                    .put("name", title).put("file", relative).put("performanceOnly", true).put("caption", caption));
            if (!writeTextAtomically(new File(folder, "session.json"), session.toString())) {
                throw new IOException("无法保存语音配置");
            }
            voice = null;
        } finally {
            temp.delete();
            if (voice != null) voice.delete();
        }
    }

    synchronized boolean updateVoiceCaption(String model, String flag, String caption) throws Exception {
        File folder = recordedModel(model);
        if (folder == null || caption.length() > 500) return false;
        JSONObject session = savedSession(folder);
        JSONArray voices = session.getJSONObject("catalog").optJSONArray("voices");
        if (voices == null) return false;
        for (int i = 0; i < voices.length(); i++) {
            JSONObject voice = voices.getJSONObject(i);
            if (voice.optBoolean("performanceOnly") && !voice.optBoolean("archived") && flag.equals(voice.optString("flag"))) {
                voice.put("caption", caption);
                return writeTextAtomically(new File(folder, "session.json"), session.toString());
            }
        }
        return false;
    }

    synchronized boolean removeVoice(String model, String flag) throws Exception {
        File folder = recordedModel(model);
        if (folder == null) return false;
        JSONObject session = savedSession(folder);
        JSONObject catalog = session.getJSONObject("catalog");
        JSONArray voices = catalog.optJSONArray("voices");
        if (voices == null) return false;
        for (int i = 0; i < voices.length(); i++) {
            JSONObject voice = voices.getJSONObject(i);
            String path = voice.optString("file");
            if (!voice.optBoolean("performanceOnly") || voice.optBoolean("archived")
                    || !flag.equals(voice.optString("flag")) || !path.startsWith(PortableConfig.VOICES)) continue;
            File audio = new File(folder, safe(path));
            String role = catalog.getString("id");
            boolean retained = wallpaperUsesVoice(folder, role, flag);
            if (retained) voice.put("archived", true);
            else voices.remove(i);
            String previous = performances(model, role);
            if (previous != null) {
                JSONObject settings = new JSONObject(previous);
                removeVoiceFromGroups(settings.optJSONObject("groups"), flag);
                if (!writePerformances(folder, settings.toString())) return false;
            }
            if (!writeTextAtomically(new File(folder, "session.json"), session.toString())) {
                if (previous != null) writePerformances(folder, previous);
                return false;
            }
            if (!retained) audio.delete();
            return true;
        }
        return false;
    }

    private boolean wallpaperUsesVoice(File folder, String role, String flag) throws Exception {
        String key = "performances:" + role;
        for (WallpaperSnapshot snapshot : new WallpaperSnapshot[]{WallpaperSnapshot.applied(context), WallpaperSnapshot.pending(context)}) {
            if (snapshot != null && folder.getName().equals(snapshot.model()) && hasVoice(snapshot.setting(key), flag)) return true;
        }
        for (String path : List.of(PortableConfig.WALLPAPERS, PortableConfig.IMPORTED)) {
            File saved = new File(folder, path);
            if (!saved.isFile()) continue;
            try (InputStream input = new FileInputStream(saved)) {
                JSONArray records = new JSONArray(new String(readBytes(input, PortableConfig.CONFIG_LIMIT), StandardCharsets.UTF_8));
                for (int i = 0; i < records.length(); i++) {
                    JSONObject settings = records.getJSONObject(i).getJSONObject("snapshot").getJSONObject("settings");
                    if (hasVoice(settings.optString(key, null), flag)) return true;
                }
            }
        }
        return false;
    }

    private void releaseArchivedVoices(String model) {
        File folder = recordedModel(model);
        if (folder == null) return;
        try {
            JSONObject session = savedSession(folder);
            JSONObject catalog = session.getJSONObject("catalog");
            JSONArray voices = catalog.optJSONArray("voices");
            if (voices == null) return;
            List<File> removed = new ArrayList<>();
            for (int i = voices.length() - 1; i >= 0; i--) {
                JSONObject voice = voices.getJSONObject(i);
                String path = voice.optString("file");
                if (!voice.optBoolean("performanceOnly") || !voice.optBoolean("archived")
                        || !path.startsWith(PortableConfig.VOICES)
                        || wallpaperUsesVoice(folder, catalog.getString("id"), voice.getString("flag"))) continue;
                removed.add(new File(folder, safe(path)));
                voices.remove(i);
            }
            if (!removed.isEmpty() && writeTextAtomically(new File(folder, "session.json"), session.toString())) {
                for (File audio : removed) if (audio.isFile() && !audio.delete()) Log.w("LovePet", "无法清理已删除的语音");
            }
        } catch (Exception error) {
            Log.w("LovePet", "无法更新已删除的语音", error);
        }
    }

    private static boolean hasVoice(String data, String flag) throws JSONException {
        if (data == null) return false;
        return removeVoiceFromGroups(new JSONObject(data).optJSONObject("groups"), flag);
    }

    private static boolean removeVoiceFromGroups(JSONObject groups, String flag) {
        if (groups == null) return false;
        boolean found = false;
        for (Iterator<String> keys = groups.keys(); keys.hasNext();) {
            String key = keys.next();
            JSONArray list = groups.optJSONArray(key);
            if (list != null) {
                for (int i = list.length() - 1; i >= 0; i--) {
                    JSONObject group = list.optJSONObject(i);
                    JSONObject tracks = group == null ? null : group.optJSONObject("tracks");
                    if (tracks == null || !flag.equals(tracks.optString("voice"))) continue;
                    found = true;
                    tracks.remove("voice");
                    if (tracks.length() == 0) list.remove(i);
                }
                if (list.length() == 0) keys.remove();
            } else {
                JSONObject tracks = groups.optJSONObject(key);
                if (tracks == null || !flag.equals(tracks.optString("voice"))) continue;
                found = true;
                tracks.remove("voice");
                if (tracks.length() == 0) keys.remove();
            }
        }
        return found;
    }

    synchronized boolean hasWorkshopSource(String id) {
        File folder = model(id);
        return folder != null && new File(folder, WorkshopPackage.SOURCE_FILE).isFile();
    }

    synchronized void exportModel(String id, Uri destination, String records, boolean includeConfig) throws Exception {
        File folder = model(id);
        if (folder == null) throw new IOException("模型文件已失效");
        File base = new File(folder, WorkshopPackage.SOURCE_FILE);
        JSONObject session = savedSession(folder);
        if (!includeConfig && !base.isFile() && session.optBoolean("hasAssetOverrides"))
            throw new IOException("请重新导入原始工坊包后导出通用底包");
        JSONArray wallpapers = includeConfig ? new JSONArray(records) : new JSONArray();
        try (OutputStream output = context.getContentResolver().openOutputStream(destination, "wt")) {
            if (output == null) throw new IOException("无法打开导出的文件");
            if (base.isFile()) {
                try (ZipSource source = new ZipSource(base)) {
                    WorkshopPackage.export(context, source, folder, session, wallpapers, output, includeConfig);
                }
            } else {
                PortableConfig.export(context, folder, session, wallpapers, output, includeConfig);
            }
        }
    }

    synchronized boolean storeConfigurationWallpapers(String raw) throws Exception {
        if (raw.length() > PortableConfig.CONFIG_LIMIT) return false;
        JSONArray records = new JSONArray(raw);
        Map<String, JSONArray> byModel = new HashMap<>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject item = records.getJSONObject(i);
            JSONObject snapshot = item.optJSONObject("snapshot");
            if (snapshot != null) byModel.computeIfAbsent(snapshot.getString("model"), key -> new JSONArray()).put(item);
        }
        File[] folders = models.listFiles(File::isDirectory);
        List<String> changed = new ArrayList<>();
        if (folders != null) for (File folder : folders) {
            File file = new File(folder, PortableConfig.WALLPAPERS);
            JSONArray values = byModel.get(folder.getName());
            if (values == null) {
                if (!file.isFile()) continue;
                if (!file.delete()) return false;
            } else if (!writeTextAtomically(file, values.toString())) {
                return false;
            }
            changed.add(folder.getName());
        }
        for (String model : changed) releaseArchivedVoices(model);
        return true;
    }

    synchronized JSONArray importedWallpapers() throws Exception {
        JSONArray result = new JSONArray();
        File[] folders = models.listFiles(File::isDirectory);
        if (folders == null) return result;
        for (File folder : folders) {
            File file = new File(folder, PortableConfig.IMPORTED);
            if (!file.isFile() || recordedModel(folder.getName()) == null) continue;
            try (InputStream input = new FileInputStream(file)) {
                JSONArray records = new JSONArray(new String(readBytes(input, PortableConfig.CONFIG_LIMIT), StandardCharsets.UTF_8));
                for (int i = 0; i < records.length(); i++) result.put(records.getJSONObject(i));
            }
        }
        return result;
    }

    synchronized void acknowledgeImportedWallpapers(String ids) throws JSONException {
        JSONArray records = new JSONArray(ids);
        for (int i = 0; i < records.length(); i++) {
            File folder = recordedModel(records.getString(i));
            if (folder != null) new File(folder, PortableConfig.IMPORTED).delete();
        }
    }

    synchronized boolean migratePerformances(String role, String value) {
        if (!role.matches("[A-Za-z0-9_-]{1,80}")) return false;
        Set<String> retained = new HashSet<>(WallpaperSnapshot.presetModels(context));
        WallpaperSnapshot applied = WallpaperSnapshot.applied(context), pending = WallpaperSnapshot.pending(context);
        if (applied != null) retained.add(applied.model());
        if (pending != null) retained.add(pending.model());
        retained.add(prefs.getString("active", ""));
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith("saved:")) retained.add(key.substring("saved:".length()));
        }
        try {
            for (String id : retained) {
                File folder = model(id);
                if (folder == null || performanceFile(folder).exists() || new File(folder, "performances.json").isFile()) continue;
                if (role.equals(savedSession(folder).getJSONObject("catalog").optString("id"))
                        && !writePerformances(folder, value)) return false;
            }
            return true;
        } catch (Exception error) {
            Log.w("BandoriLovePet", "Cannot migrate model performances", error);
            return false;
        }
    }

    synchronized void migrateDesktopPerformances() {
        File[] folders = models.listFiles(File::isDirectory);
        if (folders != null) for (File folder : folders) {
            File legacy = new File(folder, "performances.json");
            if (!legacy.isFile()) continue;
            try {
                File destination = performanceFile(folder);
                mkdir(destination.getParentFile());
                if (destination.isFile()) legacy.delete();
                else legacy.renameTo(destination);
            } catch (IOException error) {
                Log.w("BandoriLovePet", "Cannot move older package performances", error);
            }
        }
        for (String role : DesktopState.legacyPerformanceRoles(context)) {
            String key = "performances:" + role;
            String value = DesktopState.read(context, key);
            if (value != null && migratePerformances(role, value)) DesktopState.remove(context, key);
        }
    }

    synchronized void releaseUnreferencedPerformanceModels() {
        File[] folders = models.listFiles();
        if (folders == null) return;
        for (File folder : folders) {
            if (performanceFile(folder).exists() || new File(folder, "performances.json").isFile()) {
                releaseUnusedWallpaperModel(folder.getName());
            }
        }
    }

    JSONObject savedSession(File folder) throws IOException, JSONException {
        JSONObject session;
        try (InputStream input = new FileInputStream(new File(folder, "session.json"))) {
            session = new JSONObject(new String(readBytes(input, JSON_LIMIT), StandardCharsets.UTF_8));
        }
        try {
            ViewerWorkbench.recoverAttachedWorkbench(folder, session);
        } catch (Exception unavailable) {
            Log.w("LuvPet", "Could not refresh the workbench for this model", unavailable);
        }
        return session;
    }

    InputStream sessionForWeb(File folder) throws IOException {
        if (!new File(folder, "plain/viewer.json").isFile()) {
            return new FileInputStream(new File(folder, "session.json"));
        }
        try {
            JSONObject session = savedSession(folder);
            ViewerWorkbench.validateExpressions(folder, session);
            try {
                ViewerWorkbench.restoreActionLabels(folder, session);
            } catch (IOException | JSONException unavailable) {
                Log.w("LuvPet", "Could not recover authored action labels", unavailable);
            }
            return new ByteArrayInputStream(session.toString().getBytes(StandardCharsets.UTF_8));
        } catch (JSONException invalid) {
            throw new IOException("无法读取模型工作台", invalid);
        }
    }

    private JSONObject historyItem(File folder, JSONObject session, Uri source, String sourceName) throws Exception {
        return new JSONObject().put("id", folder.getName()).put("name", session.getJSONObject("catalog").getString("name"))
                .put("source", source == null ? "" : source.toString()).put("sourceName", sourceName)
                .put("added", System.currentTimeMillis());
    }

    private void rememberCurrentModel() throws Exception {
        File folder = active();
        if (folder == null || prefs.contains("saved:" + folder.getName())) return;
        JSONObject item = historyItem(folder, savedSession(folder), null, "");
        if (!prefs.edit().putString("saved:" + folder.getName(), item.toString()).commit()) {
            throw new IOException("无法保存模型记录");
        }
    }

    synchronized JSONArray history() throws IOException {
        try {
            rememberCurrentModel();
            String activeId = prefs.getString("active", "");
            List<JSONObject> items = new ArrayList<>();
            for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                if (!entry.getKey().startsWith("saved:") || !(entry.getValue() instanceof String)) continue;
                JSONObject item = new JSONObject((String) entry.getValue());
                File folder = savedFolder(item.getString("id"));
                item.put("available", folder != null && new File(folder, "session.json").isFile());
                item.put("active", activeId.equals(item.getString("id")));
                item.remove("source");
                items.add(item);
            }
            items.sort(Comparator.comparingLong((JSONObject item) -> item.optLong("added")).reversed());
            return new JSONArray(items);
        } catch (Exception error) {
            throw new IOException("无法读取模型记录", error);
        }
    }

    synchronized void useSaved(String id, int costume) throws IOException {
        File folder = savedFolder(id);
        if (folder == null || (!prefs.contains("saved:" + id) && !id.equals(prefs.getString("active", "")))) {
            throw new IOException("模型记录已失效，请重新导入。");
        }
        JSONObject catalog;
        try {
            catalog = savedSession(folder).getJSONObject("catalog");
            JSONArray costumes = catalog.getJSONArray("costumes");
            for (int i = 0; i < costumes.length(); i++) validateCostume(folder, costumes.getJSONObject(i));
        } catch (Exception error) {
            throw new IOException("模型资源已失效，请重新导入。", error);
        }
        if (!prefs.edit().putString("active", id).commit()) throw new IOException("无法切换模型");
        if (costume >= 0 && catalog.has("id")) {
            String key = "costume:" + catalog.optString("id");
            if (catalog.optString("id").matches("[A-Za-z0-9_-]{1,80}")) DesktopState.write(context, key, Integer.toString(costume));
            context.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putInt(key, costume).apply();
        }
        DesktopState.write(context, "active", id);
    }

    static void validateCostume(File folder, JSONObject item) throws Exception {
        String path = safe(item.getString("file"));
        try (InputStream input = new FileInputStream(new File(folder, path))) {
            JSONObject model = new JSONObject(new String(readBytes(input, JSON_LIMIT), StandardCharsets.UTF_8));
            boolean spine = model.optInt("type") == 9;
            if (spine != item.optBoolean("spine")) throw new IOException("Spine 模型类型与配置不一致");
            if (spine) {
                ViewerPackage.mapSpineAssets(model, (asset, kind) -> {
                    checkSavedAsset(folder, path, asset);
                    return asset;
                });
                return;
            }
            boolean modern = item.getBoolean("cubism3");
            JSONObject refs = modern ? model.getJSONObject("FileReferences") : model;
            checkSavedAsset(folder, path, refs.getString(modern ? "Moc" : "model"));
            JSONArray textures = refs.getJSONArray(modern ? "Textures" : "textures");
            for (int i = 0; i < textures.length(); i++) checkSavedAsset(folder, path, textures.getString(i));
        }
    }

    private static void checkSavedAsset(File folder, String modelPath, String reference) throws IOException {
        String path = relative(reference);
        if (modelPath.startsWith("plain/") && !path.startsWith("plain/")) path = "plain/" + path;
        if (!new File(folder, path).isFile()) throw new IOException("模型文件丢失");
    }

    synchronized void removeSaved(String id) throws IOException {
        File folder = savedFolder(id);
        if (folder == null) throw new IOException("模型记录无效");
        android.content.SharedPreferences.Editor edit = prefs.edit().remove("saved:" + id);
        boolean active = id.equals(prefs.getString("active", ""));
        if (active) edit.remove("active");
        if (!edit.commit()) throw new IOException("无法删除模型记录");
        if (active) DesktopState.write(context, "active", "");
        releaseUnusedWallpaperModel(id);
    }

    synchronized void releaseUnusedWallpaperModel(String id) {
        File folder = savedFolder(id);
        if (folder == null) return;
        if (prefs.contains("saved:" + id)) {
            releaseArchivedVoices(id);
            return;
        }
        if (id.equals(prefs.getString("active", "")) || WallpaperSnapshot.keepsModel(context, id)) return;
        delete(folder);
    }

    String documentName(Uri uri) {
        try (Cursor data = context.getContentResolver().query(uri,
                new String[] {Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            return data != null && data.moveToFirst() ? data.getString(0) : "";
        }
    }

    void verifySelectedDocument(Uri folder, String name, Uri selected) throws Exception {
        try (TreeSource tree = new TreeSource(context, folder)) {
            if (tree.isSelectedDocument(name, selected)) return;
            if (tree.has(name)) {
                try (InputStream original = context.getContentResolver().openInputStream(selected);
                     InputStream granted = tree.open(name)) {
                    if (original != null && Arrays.equals(fileHash(original), fileHash(granted))) return;
                }
            }
        }
        throw new IOException("所授权目录中找不到刚选的模型文件：" + name);
    }

    private static byte[] fileHash(InputStream input) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[128 * 1024];
        long total = 0;
        for (int size; (size = input.read(buffer)) != -1;) {
            total += size;
            if (total > MAX_BYTES) throw new IOException("模型文件超过 2 GB");
            hash.update(buffer, 0, size);
        }
        return hash.digest();
    }

    synchronized void importModel(Uri uri, String entry) throws Exception {
        String sourceName = entry == null ? documentName(uri) : entry;
        String format = extension(sourceName);
        installModel(uri, sourceName, null, staged -> {
            if (entry == null) {
                if (!Set.of("wpk", "lpk").contains(format)) throw new IOException(RolePackage.PICK_MODEL);
                try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
                    return importArchive(stream, staged, format, null);
                }
            }
            try (TreeSource tree = new TreeSource(context, uri)) {
                if (format.equals("json")) return ViewerPackage.loadJson(tree, staged, entry);
                if (!format.equals("lpk")) throw new IOException(RolePackage.PICK_MODEL);
                JSONObject workshop = tree.has("config.json") ? tree.object("config.json") : null;
                try (InputStream stream = tree.open(entry)) {
                    return importArchive(stream, staged, format, workshop);
                }
            }
        });
    }

    synchronized void importWorkshopDownload(WorkshopDownload.Job download) throws Exception {
        if (download.token.equals(prefs.getString("lastWorkshopDownload", null))) {
            DesktopState.write(context, "active", prefs.getString("active", ""));
            return;
        }
        try (InputStream stream = WorkshopDownload.open(context, download)) {
            installModel(null, download.name, download.token,
                    staged -> importArchive(stream, staged, extension(download.name), null));
        }
    }

    synchronized boolean takeWorkshopModelResult(String model) {
        if (!model.equals(prefs.getString("workshopModelToShow", null))) return false;
        prefs.edit().remove("workshopModelToShow").apply();
        return true;
    }

    private interface ArchiveLoader {
        JSONObject load(File staged) throws Exception;
    }

    private void installModel(Uri source, String sourceName, String downloadToken, ArchiveLoader loader) throws Exception {
        rememberCurrentModel();
        File staged = new File(models, UUID.randomUUID().toString());
        mkdir(staged);
        boolean installed = false;
        try {
            JSONObject session = loader.load(staged);
            session.put("version", staged.getName());
            writeJson(new File(staged, "session.json"), session);
            JSONObject item = historyItem(staged, session, source, sourceName);
            android.content.SharedPreferences.Editor update = prefs.edit().putString("active", staged.getName())
                    .putString("saved:" + staged.getName(), item.toString());
            if (downloadToken != null) {
                update.putString("lastWorkshopDownload", downloadToken)
                        .putString("workshopModelToShow", staged.getName());
            }
            if (!update.commit()) throw new IOException("无法保存当前模型");
            installed = true;
            PortableConfig.restorePersonal(context, session);
            DesktopState.write(context, "active", staged.getName());
        } finally {
            if (!installed) delete(staged);
        }
    }

    private static JSONObject importArchive(InputStream stream, File staged, String format, JSONObject workshop) throws Exception {
        if (stream == null) throw new IOException("无法打开文件");
        File incoming = new File(staged, "incoming." + format);
        copy(stream, incoming, MAX_BYTES, null);
        JSONObject session;
        try (ZipSource source = new ZipSource(incoming)) {
            session = RolePackage.loadArchive(source, staged, format, workshop);
        }
        if (format.equals("wpk")) {
            if (!incoming.renameTo(new File(staged, WorkshopPackage.SOURCE_FILE))) throw new IOException("无法保留工坊底包");
        } else if (!incoming.delete()) throw new IOException("无法清理临时模型包");
        return session;
    }

    static JSONObject renderOnly(File folder, String title, boolean modern, JSONObject preview) throws Exception {
        String file = "plain/preview.json";
        writeJson(new File(folder, file), modern
                ? new JSONObject().put("Version", 3).put("FileReferences", preview) : preview);
        JSONObject costume = new JSONObject().put("id", 1).put("name", title).put("file", file)
                .put("cubism3", modern);
        boolean spine = preview.optInt("type") == 9;
        if (spine) costume.put("spine", true);
        JSONObject catalog = new JSONObject().put("name", title).put("game", spine ? "Spine" : "Live2D")
                .put("costumes", new JSONArray().put(costume));
        return new JSONObject().put("catalog", catalog).put("limited", true);
    }

    static boolean modelJson(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".+\\.model3?\\.json");
    }

    static String relative(String value) throws IOException {
        String path = value.replace('\\', '/');
        while (path.startsWith("./")) path = path.substring(2);
        return safe(path);
    }

    static String safe(String path) throws IOException {
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ")
                    || part.matches(".*[\\\\<>:\"|?*\\x00-\\x1f].*")) {
                throw new IOException("模型包包含无效的文件路径");
            }
        }
        return path;
    }

    static String extension(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    static String hex(byte[] data) {
        StringBuilder result = new StringBuilder(data.length * 2);
        for (byte value : data) {
            result.append(Character.forDigit((value & 255) >>> 4, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    static long copy(InputStream input, File output, long limit, String digest) throws Exception {
        mkdir(output.getParentFile());
        MessageDigest hash = digest == null ? null : MessageDigest.getInstance("SHA-256");
        long total = 0;
        try (OutputStream stream = new FileOutputStream(output)) {
            byte[] buffer = new byte[128 * 1024];
            for (int count; (count = input.read(buffer)) != -1;) {
                total += count;
                if (total > limit) throw new IOException("模型资源超过 2 GB");
                stream.write(buffer, 0, count);
                if (hash != null) hash.update(buffer, 0, count);
            }
        }
        if (hash != null && !hex(hash.digest()).equals(digest)) {
            throw new IOException("角色包文件校验失败：" + output.getName());
        }
        return total;
    }

    static void mkdir(File path) throws IOException {
        if (!path.isDirectory() && !path.mkdirs()) throw new IOException("无法创建模型目录");
    }

    static void writeJson(File file, JSONObject value) throws IOException {
        writeText(file, value.toString());
    }

    static void writeText(File file, String value) throws IOException {
        mkdir(file.getParentFile());
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(value.getBytes(StandardCharsets.UTF_8));
        }
    }

    static void delete(File file) {
        if (file == null) return;
        File[] entries = file.listFiles();
        if (entries != null) for (File entry : entries) delete(entry);
        file.delete();
    }

    abstract static class Source implements AutoCloseable {
        abstract InputStream open(String file) throws IOException;
        abstract boolean has(String file) throws IOException;
        byte[] bytes(String file, int max) throws IOException {
            try (InputStream stream = open(file)) {
                return readBytes(stream, max);
            }
        }
        String text(String file) throws IOException {
            return new String(bytes(file, JSON_LIMIT), StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "");
        }
        JSONObject object(String file) throws Exception { return new JSONObject(text(file)); }
        @Override public abstract void close() throws IOException;
    }

    static byte[] readBytes(InputStream stream, int max) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[32768];
        for (int count; (count = stream.read(buffer)) != -1;) {
            if (result.size() + count > max) throw new IOException("模型配置过大");
            result.write(buffer, 0, count);
        }
        return result.toByteArray();
    }

    static final class ZipSource extends Source {
        private final ZipFile zip;
        private final Map<String, ZipEntry> entries = new LinkedHashMap<>();
        boolean invalidConfiguration;
        ZipSource(File file) throws IOException {
            zip = new ZipFile(file);
            Set<String> seen = new HashSet<>();
            try {
                int count = 0;
                for (Enumeration<? extends ZipEntry> parts = zip.entries(); parts.hasMoreElements();) {
                    ZipEntry member = parts.nextElement();
                    String name = member.getName();
                    if (++count > 20_000) throw new IOException("模型包文件过多");
                    try {
                        if (member.isDirectory()) {
                            safe(name.substring(0, name.length() - 1));
                            continue;
                        }
                        safe(name);
                        if (!seen.add(name.toLowerCase(Locale.ROOT))) throw new IOException("模型包包含重名文件");
                    } catch (IOException invalid) {
                        if (!configurationPath(name)) throw invalid;
                        invalidConfiguration = true;
                        continue;
                    }
                    entries.put(name, member);
                }
            } catch (IOException error) {
                zip.close();
                throw error;
            }
        }
        Set<String> entries() { return entries.keySet(); }
        static boolean configurationPath(String name) {
            String path = "/" + name.toLowerCase(Locale.ROOT);
            return path.contains("/lovepetconfig/") || path.contains("/lovepetcontrol/");
        }
        ZipEntry publicEntry(String name, String outputName, boolean stored) throws IOException {
            ZipEntry original = entries.get(name);
            if (original == null) throw new IOException("模型包缺少文件：" + name);
            ZipEntry result = new ZipEntry(outputName);
            if (stored) {
                result.setMethod(ZipEntry.STORED);
                result.setSize(original.getSize());
                result.setCrc(original.getCrc());
            }
            return result;
        }
        @Override boolean has(String name) { return entries.containsKey(name); }
        @Override InputStream open(String name) throws IOException {
            ZipEntry member = entries.get(name);
            if (member == null) throw new IOException("模型包缺少文件：" + name);
            return zip.getInputStream(member);
        }
        @Override public void close() throws IOException { zip.close(); }
    }

    private static final class TreeSource extends Source {
        private final Context context;
        private final Uri root;
        private final String rootId;
        private final Map<String, Map<String, String>> directories = new HashMap<>();
        TreeSource(Context context, Uri root) {
            this.context = context;
            this.root = root;
            this.rootId = DocumentsContract.getTreeDocumentId(root);
        }
        boolean isSelectedDocument(String name, Uri selected) throws IOException {
            return java.util.Objects.equals(root.getAuthority(), selected.getAuthority())
                    && DocumentsContract.isDocumentUri(context, selected)
                    && DocumentsContract.getDocumentId(selected).equals(find(name));
        }
        private Map<String, String> children(String parent) throws IOException {
            Map<String, String> known = directories.get(parent);
            if (known != null) return known;
            Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(root, parent);
            Map<String, String> names = new HashMap<>();
            try (Cursor data = context.getContentResolver().query(uri,
                    new String[] {Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
                if (data == null) throw new IOException("无法读取所选目录");
                while (data.moveToNext()) names.put(data.getString(0), data.getString(1));
            }
            directories.put(parent, names);
            return names;
        }
        private String find(String name) throws IOException {
            String id = rootId;
            for (String part : safe(name).split("/")) {
                id = children(id).get(part);
                if (id == null) return null;
            }
            return id;
        }
        @Override boolean has(String name) throws IOException { return find(name) != null; }
        @Override InputStream open(String name) throws IOException {
            String id = find(name);
            if (id == null) throw new IOException("模型目录缺少文件：" + name);
            InputStream stream = context.getContentResolver().openInputStream(
                    DocumentsContract.buildDocumentUriUsingTree(root, id));
            if (stream == null) throw new IOException("无法打开模型资源：" + name);
            return stream;
        }
        @Override public void close() {}
    }
}
