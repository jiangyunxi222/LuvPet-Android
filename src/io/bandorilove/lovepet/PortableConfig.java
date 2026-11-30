package io.bandorilove.lovepet;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class PortableConfig {
    static final String DIR = "LovePetConfig/";
    static final String PERFORMANCES = DIR + "performances.json";
    static final String WALLPAPERS = DIR + "wallpapers.json";
    static final String VOICES = DIR + "voices/";
    static final String MEDIA = DIR + "wallpaper-media/";
    static final String WORKSHOP_PROFILE = DIR + "profile/";
    static final String IMPORTED = DIR + "pending-wallpapers.json";
    private static final String MANIFEST = DIR + "manifest.json";
    private static final String SESSION = DIR + "session.json";
    private static final String FORMAT = "lovepet-portable";
    private static final String MODEL = "model/";
    static final int CONFIG_LIMIT = 512 * 1024;
    static final Set<String> AUDIO = Set.of("wav", "mp3", "ogg", "m4a", "flac");
    private static final Set<String> WALLPAPER_TYPES = Set.of("png", "jpg", "webp", "mp4");

    private PortableConfig() {}

    static boolean isPortable(ModelStore.ZipSource archive) {
        return archive.has(SESSION) || archive.has(MANIFEST);
    }

    static void export(Context context, File folder, JSONObject session, JSONArray wallpapers, OutputStream output,
            boolean includeConfig) throws Exception {
        Map<String, File> files = new LinkedHashMap<>();
        for (String name : new String[]{"plain", "assets"}) collect(new File(folder, name), MODEL + name, files, false);
        File[] root = folder.listFiles();
        if (root != null) for (File file : root) {
            if (file.isFile() && ModelStore.modelJson(file.getName())) files.put(MODEL + file.getName(), file);
        }
        if (includeConfig) {
            files.putAll(configurationFiles(context, folder, wallpapers));
        } else {
            files.keySet().removeIf(path -> path.startsWith(MODEL + WorkshopPackage.LAYER_ASSETS));
        }
        Map<String, byte[]> viewer;
        try {
            viewer = ViewerLpk.entries(folder, session, files);
        } catch (Exception error) {
            throw new IOException("无法生成标准 ViewerEX LPK", error);
        }
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            if (includeConfig) {
                JSONObject portableSession = new JSONObject(session.toString());
                portableSession.put("personal", personal(context, session));
                write(zip, MANIFEST, new JSONObject().put("format", FORMAT).put("version", 1).toString());
                write(zip, SESSION, portableSession.toString());
                if (wallpapers.length() > 0) write(zip, WALLPAPERS, portableWallpapers(wallpapers).toString());
            }
            long remaining = ModelStore.MAX_BYTES;
            for (Map.Entry<String, byte[]> entry : viewer.entrySet()) {
                remaining -= entry.getValue().length;
                if (remaining < 0) throw new IOException("分享包超过 2 GB");
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
            for (Map.Entry<String, File> entry : files.entrySet()) {
                ModelStore.safe(entry.getKey());
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                try (InputStream input = new FileInputStream(entry.getValue())) {
                    byte[] buffer = new byte[128 * 1024];
                    for (int count; (count = input.read(buffer)) != -1;) {
                        remaining -= count;
                        if (remaining < 0) throw new IOException("分享包超过 2 GB");
                        zip.write(buffer, 0, count);
                    }
                }
                zip.closeEntry();
            }
        }
    }

    private static Map<String, File> configurationFiles(Context context, File folder, JSONArray wallpapers) throws Exception {
        Map<String, File> files = new LinkedHashMap<>();
        collect(new File(folder, VOICES), VOICES.substring(0, VOICES.length() - 1), files, true);
        File performances = new File(folder, PERFORMANCES);
        if (!performances.isFile()) performances = new File(folder, "performances.json");
        if (performances.isFile()) files.put(PERFORMANCES, performances);
        for (int i = 0; i < wallpapers.length(); i++) {
            JSONObject snapshot = wallpapers.getJSONObject(i).getJSONObject("snapshot");
            if (!folder.getName().equals(snapshot.getString("model"))) throw new IOException("壁纸配置不属于此模型");
            for (String id : mediaReferences(snapshot).keySet()) {
                File file = WallpaperMedia.find(context, id);
                if (file == null) throw new IOException("壁纸素材缺失，无法导出");
                files.put(MEDIA + file.getName(), file);
            }
        }
        return files;
    }

    static void writeWorkshopProfile(Context context, File folder, JSONObject session, JSONArray wallpapers,
            ZipOutputStream zip, String prefix, long remaining) throws Exception {
        JSONArray uploaded = new JSONArray();
        JSONArray voices = session.getJSONObject("catalog").optJSONArray("voices");
        if (voices != null) for (int i = 0; i < voices.length(); i++) {
            JSONObject voice = voices.getJSONObject(i);
            if (voice.optString("file").startsWith(VOICES)) uploaded.put(voice);
        }
        JSONObject header = new JSONObject().put("format", "luvpet-workshop-profile").put("version", 1)
                .put("voices", uploaded).put("wallpapers", portableWallpapers(wallpapers)).put("personal", personal(context, session));
        byte[] data = header.toString().getBytes(StandardCharsets.UTF_8);
        if (data.length > CONFIG_LIMIT || data.length > remaining) throw new IOException("角色配置超过大小限制");
        Map<String, File> files = configurationFiles(context, folder, wallpapers);
        long size = data.length;
        for (File file : files.values()) size += file.length();
        if (size > remaining) throw new IOException("角色包超过 2 GB");
        zip.putNextEntry(new ZipEntry(prefix + "profile.json"));
        zip.write(data);
        zip.closeEntry();
        byte[] buffer = new byte[128 * 1024];
        for (Map.Entry<String, File> file : files.entrySet()) {
            ModelStore.safe(file.getKey());
            zip.putNextEntry(new ZipEntry(prefix + file.getKey().substring(DIR.length())));
            try (InputStream input = new FileInputStream(file.getValue())) {
                for (int count; (count = input.read(buffer)) != -1;) zip.write(buffer, 0, count);
            }
            zip.closeEntry();
        }
    }

    static void readWorkshopProfile(ModelStore.ZipSource source, File folder, JSONObject session, String prefix)
            throws Exception {
        String manifest = prefix + "profile.json";
        if (!source.has(manifest)) throw new IOException("工坊角色包缺少配置索引");
        byte[] data = source.bytes(manifest, CONFIG_LIMIT);
        JSONObject header = new JSONObject(new String(data, StandardCharsets.UTF_8));
        if (!"luvpet-workshop-profile".equals(header.optString("format")) || header.optInt("version") != 1)
            throw new IOException("不支持的工坊角色配置版本");
        Map<String, String> relocated = new LinkedHashMap<>();
        long remaining = ModelStore.MAX_BYTES - data.length;
        for (String name : source.entries()) {
            if (!name.startsWith(prefix) || name.equals(manifest)) continue;
            String path = DIR + name.substring(prefix.length());
            String target = path;
            long limit = Math.min(remaining, WallpaperMedia.MAX_BYTES);
            String extension = ModelStore.extension(path);
            if (PERFORMANCES.equals(path)) {
                source.object(name);
                limit = Math.min(limit, CONFIG_LIMIT);
            } else if (path.startsWith(MEDIA) && WALLPAPER_TYPES.contains(extension)) {
                target = relocateWallpaperMedia(folder, path, extension, relocated);
            } else if (!path.startsWith(VOICES) || !AUDIO.contains(extension)) {
                throw new IOException("工坊角色配置包含未知文件");
            }
            try (InputStream input = source.open(name)) {
                remaining -= ModelStore.copy(input, new File(folder, ModelStore.safe(target)), limit, null);
            }
        }
        JSONObject catalog = session.getJSONObject("catalog");
        JSONArray voices = catalog.optJSONArray("voices");
        if (voices == null) { voices = new JSONArray(); catalog.put("voices", voices); }
        int nextId = 0;
        for (int i = 0; i < voices.length(); i++) nextId = Math.max(nextId, voices.getJSONObject(i).getInt("id") + 1);
        JSONArray uploaded = header.getJSONArray("voices");
        for (int i = 0; i < uploaded.length(); i++) {
            JSONObject voice = uploaded.getJSONObject(i);
            String file = ModelStore.safe(voice.getString("file"));
            if (!file.startsWith(VOICES) || !AUDIO.contains(ModelStore.extension(file))
                    || !new File(folder, file).isFile() || !voice.getString("flag").matches("user-voice-[0-9a-f-]{36}")) {
                throw new IOException("工坊角色配置包含无效语音");
            }
            voice.remove("url");
            voices.put(voice.put("id", nextId++).put("performanceOnly", true));
        }
        importWallpapers(folder, header.getJSONArray("wallpapers"), relocated);
        if (header.has("personal")) session.put("personal", validatePersonal(header.getJSONObject("personal"), catalog));
    }

    private static void collect(File file, String name, Map<String, File> files, boolean voice) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) collect(child, name + "/" + child.getName(), files, voice);
        } else if (file.isFile() && (voice ? AUDIO : ModelStore.MEDIA).contains(ModelStore.extension(name))) {
            files.put(name, file);
        }
    }

    private static void write(ZipOutputStream zip, String name, String value) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    static JSONObject load(ModelStore.ZipSource source, File folder) throws Exception {
        JSONObject header = source.object(MANIFEST);
        if (!FORMAT.equals(header.optString("format")) || header.optInt("version") != 1) {
            throw new IOException("无法识别 LuvPet 配置包版本");
        }
        ViewerLpk.validate(source);
        JSONObject session = source.object(SESSION);
        Map<String, String> relocated = new LinkedHashMap<>();
        long remaining = ModelStore.MAX_BYTES - session.toString().getBytes(StandardCharsets.UTF_8).length;
        for (String path : source.entries()) {
            if (Set.of(MANIFEST, SESSION, WALLPAPERS).contains(path)) continue;
            if (ViewerLpk.isEntry(path)) continue;
            String target;
            long limit = remaining;
            String extension = ModelStore.extension(path);
            if (path.startsWith(MODEL) && modelAsset(path.substring(MODEL.length()))) {
                target = path.substring(MODEL.length());
            } else if (path.equals(PERFORMANCES)) {
                source.object(path);
                target = path;
                limit = Math.min(limit, CONFIG_LIMIT);
            } else if (path.startsWith(VOICES) && AUDIO.contains(extension)) {
                target = path;
                limit = Math.min(limit, WallpaperMedia.MAX_BYTES);
            } else if (path.startsWith(MEDIA) && WALLPAPER_TYPES.contains(extension)) {
                target = relocateWallpaperMedia(folder, path, extension, relocated);
                limit = Math.min(limit, WallpaperMedia.MAX_BYTES);
            } else throw new IOException("LuvPet 配置包包含未知文件");
            try (InputStream input = source.open(path)) {
                remaining -= ModelStore.copy(input, new File(folder, ModelStore.safe(target)), limit, null);
            }
        }
        validateSession(folder, session);
        if (session.has("personal")) session.put("personal", validatePersonal(session.getJSONObject("personal"), session.getJSONObject("catalog")));
        if (source.has(WALLPAPERS)) {
            importWallpapers(folder, new JSONArray(new String(source.bytes(WALLPAPERS, CONFIG_LIMIT), StandardCharsets.UTF_8)), relocated);
        }
        return session;
    }

    private static JSONObject personal(Context context, JSONObject session) throws Exception {
        JSONObject catalog = session.getJSONObject("catalog");
        String role = catalog.optString("id");
        if (!role.matches("[A-Za-z0-9_-]{1,80}")) return new JSONObject();
        JSONObject result = new JSONObject();
        String favorites = DesktopState.read(context, "favorites:" + role);
        String costume = DesktopState.read(context, "costume:" + role);
        if (favorites != null) result.put("favorites", new JSONArray(favorites));
        if (costume != null) result.put("costume", Integer.parseInt(costume));
        return validatePersonal(result, catalog);
    }

    private static JSONObject validatePersonal(JSONObject settings, JSONObject catalog) throws Exception {
        JSONObject clean = new JSONObject();
        if (settings.has("favorites")) {
            JSONArray saved = settings.getJSONArray("favorites");
            if (saved.length() > 4096) throw new IOException("收藏数量超过配置限制");
            Set<String> seen = new java.util.HashSet<>();
            JSONArray favorites = new JSONArray();
            for (int index = 0; index < saved.length(); index++) {
                String flag = saved.getString(index);
                if (flag.isBlank() || flag.length() > 300 || flag.chars().anyMatch(Character::isISOControl)) {
                    throw new IOException("收藏编号无效");
                }
                if (seen.add(flag)) favorites.put(flag);
            }
            clean.put("favorites", favorites);
        }
        if (settings.has("costume")) {
            int chosen = settings.getInt("costume");
            JSONArray costumes = catalog.getJSONArray("costumes");
            for (int index = 0; index < costumes.length(); index++) {
                if (costumes.getJSONObject(index).getInt("id") == chosen) clean.put("costume", chosen);
            }
        }
        return clean;
    }

    static void restorePersonal(Context context, JSONObject session) {
        JSONObject catalog = session.optJSONObject("catalog");
        JSONObject settings = session.optJSONObject("personal");
        if (catalog == null || settings == null) return;
        String role = catalog.optString("id");
        if (!role.matches("[A-Za-z0-9_-]{1,80}")) return;
        if (settings.has("favorites")) DesktopState.write(context, "favorites:" + role, settings.optJSONArray("favorites").toString());
        if (settings.has("costume")) DesktopState.write(context, "costume:" + role, String.valueOf(settings.optInt("costume")));
    }

    private static String relocateWallpaperMedia(File folder, String path, String extension, Map<String, String> relocated)
            throws IOException {
        String id = path.substring(MEDIA.length(), path.lastIndexOf('.'));
        if (!WallpaperMedia.valid(id) || relocated.containsKey(id)) throw new IOException("壁纸素材编号无效");
        String next = folder.getName() + "-" + UUID.randomUUID().toString().replace("-", "");
        relocated.put(id, next);
        return MEDIA + next + "." + extension;
    }

    private static void importWallpapers(File folder, JSONArray records, Map<String, String> relocated) throws Exception {
        if (records.length() > 0) {
            for (int i = 0; i < records.length(); i++) {
                JSONObject record = records.getJSONObject(i);
                JSONObject snapshot = record.getJSONObject("snapshot");
                for (Map.Entry<String, JSONObject> media : mediaReferences(snapshot).entrySet()) {
                    if (!relocated.containsKey(media.getKey())) throw new IOException("配置包缺少壁纸素材");
                }
                JSONArray scene = snapshot.getJSONArray("scene");
                for (int j = 0; j < scene.length(); j++) {
                    JSONObject layer = scene.getJSONObject(j);
                    if (layer.has("media")) layer.put("media", relocated.get(layer.getString("media")));
                }
                snapshot.getJSONObject("settings").remove("workshopBirthday");
                snapshot.put("model", folder.getName());
                for (String key : Set.of("presetId", "lastUsedPreset", "request", "previousWallpaperId")) snapshot.remove(key);
                record.getString("name");
                record.put("id", UUID.randomUUID().toString());
            }
            ModelStore.writeText(new File(folder, IMPORTED), records.toString());
        }
    }

    private static JSONArray portableWallpapers(JSONArray wallpapers) throws JSONException {
        JSONArray copy = new JSONArray(wallpapers.toString());
        for (int i = 0; i < copy.length(); i++) {
            copy.getJSONObject(i).getJSONObject("snapshot").getJSONObject("settings").remove("workshopBirthday");
        }
        return copy;
    }

    private static Map<String, JSONObject> mediaReferences(JSONObject snapshot) throws Exception {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        JSONArray scene = snapshot.getJSONArray("scene");
        if (scene.toString().length() > 64_000) throw new IOException("壁纸图层配置过大");
        for (int i = 0; i < scene.length(); i++) {
            JSONObject layer = scene.getJSONObject(i);
            if (layer.has("media")) {
                String id = layer.getString("media");
                if (!WallpaperMedia.valid(id)) throw new IOException("壁纸素材编号无效");
                result.put(id, layer);
            }
        }
        return result;
    }

    private static boolean modelAsset(String name) {
        return ModelStore.MEDIA.contains(ModelStore.extension(name)) &&
                (name.startsWith("plain/") || name.startsWith("assets/") || ModelStore.modelJson(name));
    }

    private static void validateSession(File folder, JSONObject session) throws Exception {
        JSONObject catalog = session.getJSONObject("catalog");
        if (catalog.getString("name").isBlank()) throw new IOException("模型名称为空");
        JSONArray costumes = catalog.getJSONArray("costumes");
        if (costumes.length() == 0 || costumes.length() > ViewerPackage.MAX_MODELS) throw new IOException("模型衣装无效");
        for (int i = 0; i < costumes.length(); i++) {
            JSONObject costume = costumes.getJSONObject(i);
            String path = ModelStore.safe(costume.getString("file"));
            if (!modelAsset(path) || !new File(folder, path).isFile()) throw new IOException("配置包缺少模型");
            ModelStore.validateCostume(folder, costume);
        }
        JSONArray voices = catalog.optJSONArray("voices");
        if (voices != null) for (int i = 0; i < voices.length(); i++) {
            JSONObject voice = voices.getJSONObject(i);
            String file = ModelStore.safe(voice.getString("file"));
            boolean privateVoice = file.startsWith(VOICES);
            if ((privateVoice && !AUDIO.contains(ModelStore.extension(file)))
                    || (!privateVoice && !modelAsset(file)) || !new File(folder, file).isFile()) {
                throw new IOException("配置包缺少语音文件");
            }
            voice.put("performanceOnly", privateVoice);
            if (!privateVoice) voice.remove("archived");
            voice.remove("url");
        }
        if (session.optBoolean("viewerPackage") && !new File(folder, "plain/viewer.json").isFile()) {
            throw new IOException("配置包缺少模型交互资料");
        }
        if (session.has("roleLayers")) {
            WorkshopPackage.validateStoredLayers(folder, session.getJSONArray("roleLayers"));
        }
    }
}
