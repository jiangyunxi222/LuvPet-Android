package io.bandorilove.lovepet;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Opens a workshop WPK and binds an optional control directory to its unchanged LPK. */
final class WorkshopPackage {
    static final String SOURCE_FILE = "workshop-source.wpk";
    static final String CONTROL = "LovePetControl/";
    static final String FORMAT = "bandorilovepet-role";
    static final String LAYER_ASSETS = "assets/lovepet-layers/";
    private static final String LAYER_SOURCE = "assets/layers/";
    private static final String OVERRIDE_SOURCE = "assets/overrides/";
    private static final long MAX_OVERRIDE = 64L * 1024 * 1024;
    private static final String LAYER_ID = "[a-zA-Z0-9_-]{1,64}";
    private static final String LAYER_FILENAME = LAYER_ID + "\\.(png|jpe?g|webp)";
    private static final long MAX_IMAGE_BYTES = 8L * 1024 * 1024;
    private static final long MAX_LAYER_PIXELS = 24_000_000;
    private static final Set<String> TOUCH_COMMANDS = Set.of("action", "expression", "voice", "costume", "reset");

    private WorkshopPackage() {}

    private static String modelIndex(ModelStore.ZipSource source) throws IOException {
        if (source.has("config.json")) return "config.json";
        List<String> matches = new ArrayList<>();
        for (String file : source.entries()) {
            if (file.endsWith("/config.json") && !configurationEntry(file)) matches.add(file);
        }
        if (matches.size() != 1) throw new IOException("WPK 缺少唯一的创意工坊模型配置。");
        return matches.get(0);
    }

    static String savedIdentity(File folder, String title) throws Exception {
        File archive = new File(folder, SOURCE_FILE);
        if (!archive.isFile()) return null;
        try (ModelStore.ZipSource source = new ModelStore.ZipSource(archive)) {
            byte[] config = source.bytes(modelIndex(source), ModelStore.JSON_LIMIT);
            JSONObject workshop = new JSONObject(new String(config, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", ""));
            return ViewerPackage.workshopIdentity(workshop, title);
        }
    }

    static File thumbnail(File folder) throws IOException {
        File saved = new File(folder, "workshop-cover.webp");
        if (saved.isFile()) return saved;
        File archive = new File(folder, SOURCE_FILE);
        if (!archive.isFile()) return null;
        Bitmap picture;
        try (ModelStore.ZipSource source = new ModelStore.ZipSource(archive)) {
            String index = modelIndex(source);
            String path = source.object(index).optString("previewFile");
            if (!Set.of("png", "jpg", "jpeg", "webp").contains(ModelStore.extension(path))) return null;
            String cover = index.substring(0, index.lastIndexOf('/') + 1) + ModelStore.relative(path);
            if (!source.has(cover)) return null;
            byte[] bytes = source.bytes(cover, (int) MAX_IMAGE_BYTES);
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            if (options.outWidth <= 0 || options.outHeight <= 0
                    || (long) options.outWidth * options.outHeight > MAX_LAYER_PIXELS) return null;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 320) options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (Exception invalidCover) {
            return null;
        }
        if (picture == null) return null;
        AtomicFile file = new AtomicFile(saved);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            if (!picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 83, output)) throw new IOException("无法生成模型封面");
            file.finishWrite(output);
            return saved;
        } catch (IOException error) {
            if (output != null) file.failWrite(output);
            throw error;
        } finally {
            picture.recycle();
        }
    }

    static JSONObject load(ModelStore.ZipSource source, File output) throws Exception {
        String index = modelIndex(source);
        byte[] configBytes = source.bytes(index, ModelStore.JSON_LIMIT);
        JSONObject config = new JSONObject(new String(configBytes, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", ""));
        String name = ModelStore.relative(config.getString("lpkFile"));
        if (!ModelStore.extension(name).equals("lpk")) throw new IOException("WPK 的模型配置无效");
        String prefix = index.substring(0, index.lastIndexOf('/') + 1);
        String nested = prefix + name;
        String profile = prefix + PortableConfig.WORKSHOP_PROFILE;
        Set<String> controlFiles = new HashSet<>();
        Set<String> profiles = new HashSet<>();
        for (String file : source.entries()) {
            if (file.startsWith(profile)) profiles.add(file);
            else if (file.startsWith(prefix) && configurationEntry(file.substring(prefix.length()))) controlFiles.add(file);
        }
        String directory = controlFiles.stream().anyMatch(file -> file.startsWith(prefix + PortableConfig.DIR))
                ? PortableConfig.DIR : CONTROL;
        File embedded = new File(output, "workshop.lpk");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (DigestInputStream packed = new DigestInputStream(source.open(source.has(nested) ? nested : name), digest)) {
                packed.on(!controlFiles.isEmpty());
                ModelStore.copy(packed, embedded, ModelStore.MAX_BYTES, null);
            }
            try (ModelStore.ZipSource lpk = new ModelStore.ZipSource(embedded)) {
                boolean hasConfiguration = source.invalidConfiguration || !controlFiles.isEmpty() || !profiles.isEmpty();
                if (hasConfiguration && !source.invalidConfiguration) {
                    String lpkHash = ModelStore.hex(digest.digest());
                    JSONObject configured = RolePackage.withOptionalConfig(output, staged -> {
                        JSONObject controls = null;
                        Map<String, File> overrides = new LinkedHashMap<>();
                        if (!controlFiles.isEmpty()) {
                            JSONObject manifest = source.object(prefix + directory + "manifest.json");
                            if (!lpkHash.equals(manifest.getString("lpk_sha256"))) throw new IOException("工坊底包校验失败");
                            if (lpk.invalidConfiguration || lpk.entries().stream().anyMatch(ModelStore.ZipSource::configurationPath)) {
                                throw new IOException("工坊底包已包含控制目录");
                            }
                            controls = readControls(source, prefix, directory, manifest, configBytes, controlFiles, staged, overrides);
                            if (controls.has("touch")) validateTouch(controls.getJSONObject("touch"), lpk, layerIds(controls.optJSONArray("layers")));
                        }
                        for (String member : overrides.keySet()) {
                            if (!lpk.has(member)) throw new IOException("找不到要替换的底包素材：" + member);
                        }
                        JSONObject session = ViewerPackage.loadLpk(lpk, staged, config, overrides)
                                .put("workshopBase", true).put("hasAssetOverrides", !overrides.isEmpty());
                        for (File file : overrides.values()) java.nio.file.Files.delete(file.toPath());
                        if (controls != null) session = applyControls(session, controls);
                        if (!profiles.isEmpty()) PortableConfig.readWorkshopProfile(source, staged, session, profile);
                        return session;
                    });
                    if (configured != null) return configured;
                }
                return ViewerPackage.loadLpk(lpk, output, config).put("workshopBase", true)
                        .put("configSkipped", hasConfiguration);
            }
        } finally {
            embedded.delete();
        }
    }

    private static boolean configurationEntry(String path) {
        return ModelStore.ZipSource.configurationPath(path);
    }

    static void export(Context context, ModelStore.ZipSource source, File folder, JSONObject session, JSONArray wallpapers,
            OutputStream output, boolean includeConfig) throws Exception {
        String index = modelIndex(source);
        JSONObject config = source.object(index);
        String prefix = index.substring(0, index.lastIndexOf('/') + 1);
        String profile = prefix + PortableConfig.WORKSHOP_PROFILE;
        String lpk = ModelStore.relative(config.getString("lpkFile"));
        String wrapper = "";
        if (prefix.isEmpty()) {
            String item = config.optString("fileId");
            if (!item.matches("[0-9]{1,20}")) {
                item = lpk.substring(lpk.lastIndexOf('/') + 1).replaceFirst("(?i)\\.lpk$", "");
            }
            if (item.matches("[0-9]{1,20}")) wrapper = item + "/";
        }
        String cover = config.optString("previewFile");
        Set<String> ordered = new LinkedHashSet<>();
        if (!cover.isEmpty() && source.has(prefix + ModelStore.relative(cover))) ordered.add(prefix + ModelStore.relative(cover));
        ordered.add(source.has(prefix + lpk) ? prefix + lpk : lpk);
        ordered.add(index);
        Set<String> stored = Set.copyOf(ordered);
        ordered.addAll(source.entries());
        try (ZipOutputStream archive = new ZipOutputStream(output)) {
            long total = 0;
            byte[] buffer = new byte[128 * 1024];
            for (String name : ordered) {
                if (name.startsWith(profile) || ((!includeConfig || session.optBoolean("configSkipped"))
                        && name.startsWith(prefix) && configurationEntry(name.substring(prefix.length())))) continue;
                ZipEntry entry = source.publicEntry(name, wrapper + name, stored.contains(name));
                archive.putNextEntry(entry);
                try (InputStream stream = source.open(name)) {
                    for (int count; (count = stream.read(buffer)) != -1;) {
                        total += count;
                        if (total > ModelStore.MAX_BYTES) throw new IOException("通用底包超过 2 GB");
                        archive.write(buffer, 0, count);
                    }
                }
                archive.closeEntry();
            }
            if (includeConfig) PortableConfig.writeWorkshopProfile(context, folder, session, wallpapers,
                    archive, wrapper + profile, ModelStore.MAX_BYTES - total);
        }
    }

    private static JSONObject readControls(ModelStore.ZipSource source, String prefix, String directory,
            JSONObject manifest, byte[] config, Set<String> controlFiles, File output, Map<String, File> overrides) throws Exception {
        if (!FORMAT.equals(manifest.optString("format")) || !Integer.valueOf(4).equals(manifest.opt("version"))) {
            throw new IOException("请选择符合 LuvPet v4 协议的控制目录。");
        }
        JSONObject hashes = manifest.getJSONObject("files_sha256");
        String catalog = directory + "catalog.json";
        if (!manifest.getString("lpk_sha256").matches("[a-f0-9]{64}")) {
            throw new IOException("工坊控制清单无效");
        }
        byte[] data = source.bytes(prefix + catalog, ModelStore.JSON_LIMIT);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        if (!ModelStore.hex(digest.digest(config)).equals(manifest.getString("config_sha256"))
                || !ModelStore.hex(digest.digest(data)).equals(hashes.getString(catalog))) {
            throw new IOException("工坊配置或控制目录校验失败");
        }
        JSONObject settings = new JSONObject(new String(data, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", ""));
        for (String key : List.of("name", "game", "group")) {
            if (!validLabel(settings.opt(key))) throw new IOException("工坊控制目录缺少名称或分组");
        }
        if (settings.has("costumeNames")) {
            JSONObject names = settings.getJSONObject("costumeNames");
            for (Iterator<String> it = names.keys(); it.hasNext();) {
                String name = ModelStore.safe(it.next());
                if (!validLabel(names.opt(name))) throw new IOException("工坊控制目录的衣装名称无效");
            }
        }
        if (settings.has("menuAreas")) {
            JSONArray menus = settings.getJSONArray("menuAreas");
            if (menus.length() > 128) throw new IOException("工坊控制目录的菜单区域过多");
            for (int i = 0; i < menus.length(); i++) {
                if (!validLabel(menus.opt(i))) throw new IOException("工坊控制目录的菜单区域无效");
            }
        }
        Set<String> files = new HashSet<>(Set.of(prefix + directory + "manifest.json", prefix + catalog));
        if (settings.has("layers")) {
            if (!PortableConfig.DIR.equals(directory)) throw new IOException("新版图层需放在 LovePetConfig 目录");
            extractLayers(source, output, prefix, directory, settings.getJSONArray("layers"), hashes, files);
        }
        if (settings.has("overrides")) {
            if (!PortableConfig.DIR.equals(directory)) throw new IOException("素材替换需放在 LovePetConfig 目录");
            JSONObject mapping = settings.getJSONObject("overrides");
            if (mapping.length() > 32) throw new IOException("替换素材过多");
            long size = 0;
            for (Iterator<String> it = mapping.keys(); it.hasNext();) {
                String member = ModelStore.safe(it.next());
                String asset = mapping.getString(member);
                if (member.equals(ViewerPackage.LPK_METADATA) || member.equals("config.mlve")
                        || !asset.matches(OVERRIDE_SOURCE + LAYER_ID + "\\.(png|jpe?g|webp|json|mtn|moc3?|wav|mp3|m4a|ogg|flac)")
                        || !files.add(prefix + directory + asset)) throw new IOException("替换素材映射无效");
                String hash = hashes.getString(directory + asset);
                if (!hash.matches("[a-f0-9]{64}")) throw new IOException("替换素材哈希无效");
                File file = new File(output, "lovepet-override-" + overrides.size());
                try (InputStream input = source.open(prefix + directory + asset)) {
                    long copied = ModelStore.copy(input, file, Math.min(MAX_OVERRIDE, 4 * MAX_OVERRIDE - size), hash);
                    if (copied == 0) throw new IOException("替换素材为空");
                    size += copied;
                }
                overrides.put(member, file);
            }
        }
        if (!files.equals(controlFiles) || hashes.length() != files.size() - 1) {
            throw new IOException("工坊扩展目录与图层引用不一致");
        }
        return settings;
    }

    private static Set<String> layerIds(JSONArray layers) throws Exception {
        Set<String> ids = new HashSet<>();
        if (layers == null) return ids;
        if (layers.length() > 24) throw new IOException("工坊图层过多");
        for (int i = 0; i < layers.length(); i++) {
            String id = layers.getJSONObject(i).getString("id");
            if (!id.matches(LAYER_ID) || !ids.add(id)) throw new IOException("工坊图层编号无效或重复");
        }
        return ids;
    }

    private static void extractLayers(ModelStore.ZipSource source, File output, String prefix, String directory,
            JSONArray layers, JSONObject hashes, Set<String> files) throws Exception {
        layerIds(layers);
        long total = 0, pixels = 0;
        for (int i = 0; i < layers.length(); i++) {
            JSONObject layer = layers.getJSONObject(i);
            String asset = validateLayer(layer, LAYER_SOURCE);
            String member = prefix + directory + asset;
            String stored = LAYER_ASSETS + asset.substring(LAYER_SOURCE.length());
            if (files.add(member)) {
                String hash = hashes.getString(directory + asset);
                if (!hash.matches("[a-f0-9]{64}")) throw new IOException("工坊图层校验值无效");
                File target = new File(output, stored);
                try (InputStream input = source.open(member)) {
                    total += ModelStore.copy(input, target, Math.min(MAX_IMAGE_BYTES, 4 * MAX_IMAGE_BYTES - total), hash);
                }
                pixels += layerPixels(target);
                if (pixels > MAX_LAYER_PIXELS) throw new IOException("工坊图层图片合计超过 2400 万像素");
            }
            layer.put("asset", stored);
        }
    }

    static void validateStoredLayers(File folder, JSONArray layers) throws Exception {
        layerIds(layers);
        Set<String> checked = new HashSet<>();
        long pixels = 0, bytes = 0;
        for (int i = 0; i < layers.length(); i++) {
            String asset = validateLayer(layers.getJSONObject(i), LAYER_ASSETS);
            if (checked.add(asset)) {
                File file = new File(folder, asset);
                bytes += file.length();
                if (bytes > 4 * MAX_IMAGE_BYTES) throw new IOException("工坊图层图片超过 32 MiB");
                pixels += layerPixels(file);
                if (pixels > MAX_LAYER_PIXELS) throw new IOException("工坊图层图片合计超过 2400 万像素");
            }
        }
    }

    private static String validateLayer(JSONObject layer, String directory) throws Exception {
        String asset = layer.getString("asset");
        String name = layer.getString("name");
        if (layer.length() != 10 || !validLabel(name) || name.length() > 128
                || !Set.of("behind", "front").contains(layer.getString("plane"))
                || !(layer.opt("visible") instanceof Boolean) || !asset.matches(directory + LAYER_FILENAME)) {
            throw new IOException("工坊图层配置无效");
        }
        range(layer, "x", -2, 3);
        range(layer, "y", -2, 3);
        range(layer, "width", .01, 3);
        range(layer, "rotation", -180, 180);
        range(layer, "opacity", 0, 1);
        return asset;
    }

    private static long layerPixels(File file) throws IOException {
        if (!file.isFile() || file.length() == 0 || file.length() > MAX_IMAGE_BYTES) {
            throw new IOException("缺少图层图片或图片超过 8 MiB");
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        String mime = ModelStore.extension(file.getName()).replace("jpg", "jpeg");
        if (options.outWidth < 1 || options.outHeight < 1 || options.outWidth > 4096 || options.outHeight > 4096
                || !("image/" + mime).equals(options.outMimeType)) {
            throw new IOException("工坊图层图片无效或超过 4096 像素");
        }
        return (long) options.outWidth * options.outHeight;
    }

    private static void range(JSONObject layer, String key, double min, double max) throws IOException {
        Object value = layer.opt(key);
        if (!(value instanceof Number) || !(((Number) value).doubleValue() >= min && ((Number) value).doubleValue() <= max)) {
            throw new IOException("工坊图层参数无效：" + key);
        }
    }

    private static void validateTouch(JSONObject touch, ModelStore.ZipSource lpk, Set<String> layers) throws Exception {
        if (touch.length() > ViewerPackage.MAX_MODELS) throw new IOException("工坊触控模型过多");
        for (Iterator<String> models = touch.keys(); models.hasNext();) {
            String member = ModelStore.safe(models.next());
            if (!lpk.has(member)) throw new IOException("工坊触控模型不存在：" + member);
            JSONObject entry = touch.getJSONObject(member);
            if (entry.has("tap") && !validLabel(entry.opt("tap"))) throw new IOException("工坊全身触控动作无效");
            JSONArray areas = entry.getJSONArray("areas");
            if (areas.length() > 128) throw new IOException("工坊触控区域过多");
            for (int i = 0; i < areas.length(); i++) validateTouchArea(areas.getJSONObject(i), layers);
        }
    }

    private static void validateTouchArea(JSONObject area, Set<String> layers) throws Exception {
        int choices = (area.has("group") ? 1 : 0) + (area.has("type") ? 1 : 0) + (area.has("menu") ? 1 : 0);
        if (!validLabel(area.opt("id")) || !validLabel(area.opt("name")) || choices != 1
                || area.has("order") && !(area.opt("order") instanceof Integer)
                || area.has("menu") && !Boolean.TRUE.equals(area.opt("menu"))
                || area.has("group") && !validLabel(area.opt("group"))) {
            throw new IOException("工坊触控区域配置无效");
        }
        if (area.has("type")) {
            String kind = area.getString("type");
            Object item = area.opt("item");
            boolean valid = "layer".equals(kind) ? item instanceof String && layers.contains(item)
                    : TOUCH_COMMANDS.contains(kind) && ("reset".equals(kind) || item instanceof Integer && (int) item >= 0);
            if (!valid) {
                throw new IOException("工坊触控动作类别或编号无效");
            }
        }
        if (area.has("box")) {
            JSONArray box = area.getJSONArray("box");
            if (box.length() != 4) throw new IOException("工坊自定义触控框无效");
            double[] values = new double[4];
            for (int i = 0; i < values.length; i++) {
                Object value = box.get(i);
                if (!(value instanceof Number) || !(Math.abs(((Number) value).doubleValue()) <= 1e7)) {
                    throw new IOException("工坊自定义触控框坐标无效");
                }
                values[i] = ((Number) value).doubleValue();
            }
            if (values[0] >= values[2] || values[1] >= values[3]) throw new IOException("工坊自定义触控框无效");
        }
    }

    private static boolean validLabel(Object value) {
        return value instanceof String && !((String) value).isBlank() && ((String) value).length() <= 200;
    }

    private static JSONObject applyControls(JSONObject session, JSONObject controls) throws Exception {
        JSONObject catalog = session.getJSONObject("catalog");
        for (String key : List.of("name", "game", "group")) catalog.put(key, controls.getString(key).trim());
        JSONArray costumes = catalog.getJSONArray("costumes");
        JSONObject names = controls.optJSONObject("costumeNames");
        for (int i = 0; names != null && i < costumes.length(); i++) {
            JSONObject costume = costumes.getJSONObject(i);
            String key = costume.optString("viewerKey");
            if (names.has(key)) costume.put("name", names.getString(key).trim());
        }
        if (session.optBoolean("limited")) costumes.getJSONObject(0).put("name", catalog.getString("name"));
        // Save the verified policy alongside the catalog. The native graph stays the same as the base LPK.
        JSONObject policy = new JSONObject().put("menuAreas", controls.optJSONArray("menuAreas"))
                .put("touch", controls.optJSONObject("touch"));
        return session.put("viewerControls", policy).put("roleLayers", controls.optJSONArray("layers"));
    }
}
