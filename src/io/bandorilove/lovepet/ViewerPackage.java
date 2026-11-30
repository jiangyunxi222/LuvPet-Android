package io.bandorilove.lovepet;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ViewerPackage {
    static final String LPK_METADATA = "1d862f7d02e6008f4550188a31ca654f"; // MD5 of config.mlve.
    static final int MAX_MODELS = 384;
    static final class WorkshopConfigRequired extends IOException {
        WorkshopConfigRequired() { super("创意工坊 LPK 需要同目录的 config.json，也可以导入完整 WPK"); }
    }
    private static final Pattern SUBMODEL = Pattern.compile("(?:^|;)\\s*(?:add_submodel|change_cos|change_model)\\s+((?:\\\\ |[^\\s;])+)");
    private static final Pattern START_SUBMODEL = Pattern.compile("(?:^|;)\\s*add_submodel\\s+((?:\\\\ |[^\\s;])+)");
    private static final Pattern TEXTURE = Pattern.compile("(?:^|;)\\s*replace_tex\\s+(\\d{1,5})\\s+((?:\\\\ |[^\\s;])+)");
    private static final Pattern EXPRESSION = Pattern.compile("(?:^|;)\\s*set_exp\\s+((?:\\\\ |[^\\s;])+)");
    private final ModelStore.Source source;
    private final Function mask;
    private final File folder;
    private final Map<String, File> overrides;
    private final Map<String, String> exported = new HashMap<>();
    private long remaining = ModelStore.MAX_BYTES;

    private ViewerPackage(ModelStore.Source source, Function mask, File folder, Map<String, File> overrides) {
        this.source = source;
        this.mask = mask;
        this.folder = folder;
        this.overrides = overrides;
    }

    static JSONObject loadLpk(ModelStore.ZipSource source, File output, JSONObject workshop) throws Exception {
        return loadLpk(source, output, workshop, Map.of());
    }

    static JSONObject loadJson(ModelStore.Source source, File output, String entry) throws Exception {
        String file = ModelStore.relative(entry);
        ViewerPackage loader = new ViewerPackage(source, name -> new byte[0], output, Map.of());
        Parts parts = Parts.read(loader.model(file));
        if (parts == null) throw new IOException("请选择 Live2D 或 Spine 模型配置 JSON");
        String title = new File(file).getName().replaceFirst("(?i)(?:\\.model3?)?\\.json$", "");
        return loader.importGraph(file, parts, title, Map.of(file, title), "json:" + file);
    }

    static JSONObject loadLpk(ModelStore.ZipSource source, File output, JSONObject workshop, Map<String, File> overrides) throws Exception {
        JSONObject meta = source.object(source.has(LPK_METADATA) ? LPK_METADATA : "config.mlve");
        String kind = meta.optString("type");
        if (!Set.of("STD2_0", "STM_1_0").contains(kind)) throw new IOException("暂不支持此 LPK 类型：" + kind);
        Function masks = masks(meta, workshop);
        Map<String, String> entries = entries(meta, source);
        if (kind.equals("STM_1_0") && !meta.optBoolean("encrypt", true) && !entries.isEmpty()) {
            try (InputStream sample = source.open(entries.keySet().iterator().next())) {
                byte[] prefix = new byte[128];
                int count = sample.read(prefix);
                if (count > 0 && !text(prefix, count).trim().startsWith("{")) masks = name -> mask("");
            }
        }
        ViewerPackage loader = new ViewerPackage(source, masks, output, overrides);
        for (String entry : entries.keySet()) {
            Parts parts = Parts.read(loader.model(entry));
            if (parts == null) continue;
            String title = workshop == null ? "" : workshop.optString("title");
            if (title.isEmpty()) title = meta.optString("name", "Live2D 模型");
            String identity = workshop != null ? workshopIdentity(workshop, title)
                    : "lpk:" + meta.optString("id", entry);
            return loader.importGraph(entry, parts, title, entries, identity);
        }
        throw new IOException("模型包里没有可预览的 Live2D 或 Spine 模型");
    }

    static String workshopIdentity(JSONObject workshop, String title) {
        return workshop.optString("fileId", workshop.optString("title", title));
    }

    private static Map<String, String> entries(JSONObject metadata, ModelStore.ZipSource source) throws Exception {
        Map<String, String> entries = new LinkedHashMap<>();
        JSONArray list = metadata.optJSONArray("list");
        if (list != null) for (int i = 0; i < list.length(); i++) {
            JSONArray costumes = list.getJSONObject(i).optJSONArray("costume");
            if (costumes == null) continue;
            for (int j = 0; j < costumes.length(); j++) {
                JSONObject costume = costumes.getJSONObject(j);
                String path = costume.optString("path");
                if (!path.isEmpty()) entries.putIfAbsent(ModelStore.relative(path), costume.optString("name"));
            }
        }
        if (entries.isEmpty()) {
            for (String name : source.entries()) {
                if (!ModelStore.ZipSource.configurationPath(name) && ModelStore.modelJson(name)) entries.put(name, "");
            }
        }
        return entries;
    }

    private interface Function {
        byte[] forMember(String name);
    }

    private static Function masks(JSONObject meta, JSONObject workshop) throws Exception {
        if (!meta.optBoolean("encrypt", true)) return name -> new byte[0];
        String id = meta.optString("id");
        if (id.isEmpty() || id.length() > 128) throw new IOException("LPK 缺少有效的模型编号");
        if (!meta.optString("type").equals("STM_1_0")) return name -> mask(id + name);
        if (workshop == null) throw new WorkshopConfigRequired();
        String item = workshop.optString("fileId");
        if (item.isEmpty()) {
            String file = ModelStore.relative(workshop.getString("lpkFile"));
            item = file.substring(file.lastIndexOf('/') + 1).replaceFirst("(?i)\\.lpk$", "");
        }
        String tag = workshop.optString("metaData");
        if (!item.matches("[0-9]{1,24}") || tag.isEmpty() || tag.length() > 256) {
            throw new IOException("创意工坊 LPK 配置缺少物品编号或元数据");
        }
        String prefix = id + item;
        return name -> mask(prefix + name + tag);
    }

    private static byte[] mask(String seed) {
        long key = 0;
        PrimitiveIterator.OfInt characters = seed.codePoints().iterator();
        while (characters.hasNext()) key = (key * 31 + characters.nextInt()) & 0xffffffffL;
        byte[] mask = new byte[1024];
        for (int i = 0; i < mask.length; i++) {
            key = ((2531011 + 214013 * key) >>> 16) & 0xffff;
            mask[i] = (byte) key;
        }
        return mask;
    }

    private static void decode(byte[] data, int count, byte[] mask, long offset) {
        if (mask.length == 0) return;
        for (int i = 0; i < count; i++) data[i] ^= mask[(int) ((offset + i) & 1023)];
    }

    private static String text(byte[] data, int count) {
        return new String(data, 0, count, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", "");
    }

    private JSONObject model(String name) throws Exception {
        File replacement = overrides.get(name);
        if (replacement != null) {
            if (replacement.length() > ModelStore.JSON_LIMIT) throw new IOException("替换模型配置过大");
            return new JSONObject(text(java.nio.file.Files.readAllBytes(replacement.toPath()), (int) replacement.length()));
        }
        byte[] data = source.bytes(name, ModelStore.JSON_LIMIT);
        decode(data, data.length, mask.forMember(name), 0);
        return new JSONObject(text(data, data.length));
    }

    private String member(String model, String reference) throws IOException {
        String name = ModelStore.relative(reference);
        int slash = model.lastIndexOf('/');
        if (slash < 0) return name;
        String nested = model.substring(0, slash + 1) + name;
        return source.has(nested) ? nested : name;
    }

    private JSONObject importGraph(String root, Parts first, String title, Map<String, String> listed, String identity) throws Exception {
        Map<String, Parts> pending = new LinkedHashMap<>();
        JSONObject graph = new JSONObject();
        Set<String> menus = new LinkedHashSet<>();
        pending.put(root, first);
        for (String name : listed.keySet()) {
            if (name.equals(root)) continue;
            if (pending.size() >= MAX_MODELS) throw new IOException("模型包的衣装过多");
            Parts parts = Parts.read(model(name));
            if (parts != null) pending.put(name, parts);
        }
        while (!pending.isEmpty()) {
            Iterator<Map.Entry<String, Parts>> cursor = pending.entrySet().iterator();
            Map.Entry<String, Parts> entry = cursor.next();
            String name = entry.getKey();
            Parts parts = entry.getValue();
            cursor.remove();
            boolean menu = parts.id.endsWith("_menu");
            if (menu) menus.add(name);
            JSONObject refs = assets(name, parts, parts.id.endsWith("_hits"));
            JSONObject resources = new JSONObject();
            JSONObject links = new JSONObject();
            graph.put(name, new JSONObject().put("id", parts.id).put("modern", parts.modern)
                    .put("model", refs).put("areas", parts.areas).put("groups", parts.groups)
                    .put("expressions", parts.expressions).put("dragParams", parts.dragParams).put("dragEnabled", parts.dragEnabled)
                    .put("controllers", parts.interactionControllers).put("options", parts.options)
                    .put("nativeOptions", parts.nativeOptions)
                    .put("resources", resources).put("links", links));
            Iterator<String> groups = parts.groups.keys();
            while (groups.hasNext()) {
                JSONArray rows = parts.groups.optJSONArray(groups.next());
                if (rows == null) continue;
                for (int i = 0; i < Math.min(512, rows.length()); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    if (!parts.spine) {
                        optional(name, row.optString(parts.key("File", "file")), parts.modern ? "motion3" : "motion", resources);
                    }
                    optional(name, row.optString(parts.key("Sound", "sound")), "sound", resources);
                    for (String command : List.of(row.optString(parts.key("Command", "command")),
                            row.optString(parts.key("PostCommand", "post_command")))) {
                        Matcher texture = TEXTURE.matcher(command);
                        while (texture.find()) optional(name, texture.group(2).replace("\\ ", " "), "texture", resources);
                        Matcher expression = EXPRESSION.matcher(command);
                        while (expression.find()) optional(name, expression.group(1).replace("\\ ", " "), "expression", resources);
                        Matcher child = SUBMODEL.matcher(command);
                        while (child.find()) {
                            String target = child.group(1).replace("\\ ", " ");
                            String ref;
                            try { ref = member(name, target); }
                            catch (IOException ignored) { continue; }
                            if (!source.has(ref)) continue;
                            if (!target.equals(ref)) links.put(target, ref);
                            if (graph.has(ref) || pending.containsKey(ref) || menus.contains(ref)) continue;
                            Parts next = Parts.read(model(ref));
                            if (next == null) continue;
                            if (graph.length() + pending.size() >= MAX_MODELS) throw new IOException("模型包的子模型过多");
                            pending.put(ref, next);
                        }
                    }
                }
            }
            for (int i = 0; i < parts.expressions.length(); i++) {
                JSONObject expression = parts.expressions.optJSONObject(i);
                if (expression != null) optional(name, expression.optString(parts.key("File", "file")), "expression", resources);
            }
        }
        String visible = carrierInitial(root, first, graph, menus);
        JSONObject descriptor = new JSONObject().put("root", root).put("initial", visible).put("models", graph)
                .put("menuModels", new JSONArray(menus));
        ModelStore.writeJson(new File(folder, "plain/viewer.json"), descriptor);
        JSONObject selected = graph.getJSONObject(visible);
        JSONObject workbench = selected.getJSONObject("model").optInt("type") == 9 ? null
                : ViewerWorkbench.build(folder, title, identity, listed, graph, root, visible);
        if (workbench != null) return workbench;
        return ModelStore.renderOnly(folder, title, selected.getBoolean("modern"), selected.getJSONObject("model"))
                .put("viewerPackage", true);
    }

    private static String carrierInitial(String root, Parts first, JSONObject graph, Set<String> menus)
            throws JSONException {
        if (!first.id.contains("l2d_carrier_")) return root;
        Map<String, JSONArray> groups = new HashMap<>();
        List<String> switches = new ArrayList<>();
        first.groups.keys().forEachRemaining(key -> {
            String name = key.toLowerCase(Locale.ROOT);
            groups.put(name, first.groups.optJSONArray(key));
            if (name.startsWith("carrier_switch_")) switches.add(name);
        });
        Collections.sort(switches);
        JSONObject links = graph.getJSONObject(root).getJSONObject("links");
        Set<String> visited = new HashSet<>();
        // Look through the startup sequence before falling back to other outfit switches.
        for (List<String> pending : List.of(new ArrayList<>(List.of("start")), switches)) {
            for (int position = 0; position < pending.size(); position++) {
                if (visited.size() >= 32) return root;
                String target = pending.get(position);
                if (!visited.add(target)) continue;
                String[] selector = target.split(":", 2);
                JSONArray rows = groups.get(selector[0].trim());
                if (rows == null) continue;
                for (int i = 0; i < Math.min(rows.length(), 512); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null || (selector.length == 2 &&
                            !selector[1].trim().equalsIgnoreCase(row.optString(first.key("Name", "name"))))) continue;
                    for (String key : List.of(first.key("Command", "command"), first.key("PostCommand", "post_command"))) {
                        Matcher match = START_SUBMODEL.matcher(row.optString(key));
                        while (match.find()) {
                            String childName = match.group(1).replace("\\ ", " ");
                            String ref = links.optString(childName, childName);
                            JSONObject child = graph.optJSONObject(ref);
                            if (!menus.contains(ref) && child != null && child.getJSONObject("model").has(
                                    child.getBoolean("modern") ? "Textures" : "textures")) return ref;
                        }
                    }
                    String next = row.optString(first.key("NextMtn", "next_mtn")).trim().toLowerCase(Locale.ROOT);
                    if (!next.isEmpty() && !visited.contains(next) && !pending.contains(next)) pending.add(next);
                }
            }
        }
        return root;
    }

    private void optional(String model, String reference, String kind, JSONObject resources) throws Exception {
        if (reference.isEmpty() || resources.has(reference)) return;
        try {
            resources.put(reference, asset(member(model, reference), kind));
        } catch (IOException ignored) {
            // An unsupported optional motion or sound does not prevent previewing the model.
        }
    }

    private JSONObject assets(String model, Parts parts, boolean layer) throws Exception {
        if (parts.spine) return spineAssets(model, parts.refs);
        for (String command : parts.commands(parts.modern ? "Start" : "start")) {
            Matcher match = TEXTURE.matcher(command);
            while (match.find()) {
                int index = Integer.parseInt(match.group(1));
                String texture = match.group(2).replace("\\ ", " ");
                try {
                    if (index < parts.textures.size() && source.has(member(model, texture))) parts.textures.set(index, texture);
                } catch (IOException ignored) {
                    // The declared model texture remains usable when an optional replacement is invalid.
                }
            }
        }
        JSONObject result = new JSONObject().put(parts.mocKey, asset(member(model, parts.refs.getString(parts.mocKey)),
                parts.modern ? "moc3" : "moc"));
        if (layer) return result;
        JSONArray textures = new JSONArray();
        for (int i = 0; i < parts.textures.size(); i++) {
            textures.put(asset(member(model, parts.textures.get(i)), "texture"));
        }
        result.put(parts.modern ? "Textures" : "textures", textures);
        for (String key : parts.modern ? List.of("Physics", "Pose") : List.of("physics", "pose")) {
            Object reference = parts.refs.opt(key);
            if (reference instanceof String && !((String) reference).isEmpty()) {
                result.put(key, asset(member(model, (String) reference), "json"));
            }
        }
        return result;
    }

    private JSONObject spineAssets(String model, JSONObject configuration) throws Exception {
        return mapSpineAssets(configuration, (path, kind) -> asset(member(model, path), kind));
    }

    interface SpineAsset {
        String resolve(String path, String kind) throws Exception;
    }

    static JSONObject mapSpineAssets(JSONObject configuration, SpineAsset asset) throws Exception {
        JSONArray atlases = configuration.getJSONArray("atlases");
        if (atlases.length() == 0 || atlases.length() > 64) throw new IOException("Spine 图集配置无效");
        JSONArray decoded = new JSONArray();
        for (int i = 0; i < atlases.length(); i++) {
            JSONObject atlas = atlases.getJSONObject(i);
            JSONArray names = atlas.getJSONArray("tex_names"), textures = atlas.getJSONArray("textures");
            if (names.length() == 0 || names.length() > 64 || names.length() != textures.length()) {
                throw new IOException("Spine 图集页和贴图必须一一对应");
            }
            JSONArray files = new JSONArray();
            for (int page = 0; page < textures.length(); page++) {
                if (names.getString(page).isEmpty()) throw new IOException("Spine 图集页名称无效");
                files.put(asset.resolve(textures.getString(page), "texture"));
            }
            decoded.put(new JSONObject().put("atlas", asset.resolve(atlas.getString("atlas"), "atlas"))
                    .put("tex_names", names).put("textures", files));
        }
        return new JSONObject().put("type", 9).put("skeleton", asset.resolve(configuration.getString("skeleton"), "skeleton"))
                .put("atlases", decoded);
    }

    private String asset(String reference, String kind) throws Exception {
        String name = ModelStore.relative(reference);
        String cacheKey = kind + ":" + name;
        if (exported.containsKey(cacheKey)) return exported.get(cacheKey);
        File replacement = overrides.get(name);
        byte[] key = replacement == null ? mask.forMember(name) : new byte[0];
        byte[] buffer = new byte[128 * 1024];
        File root = new File(folder, "plain");
        ModelStore.mkdir(root);
        try (InputStream packed = new BufferedInputStream(replacement == null ? source.open(name) : new java.io.FileInputStream(replacement))) {
            int count = 0;
            while (count < 128) {
                int n = packed.read(buffer, count, 128 - count);
                if (n < 0) break;
                count += n;
            }
            decode(buffer, count, key, 0);
            String file = "resource-" + exported.size() + suffix(buffer, count, kind);
            long offset = 0;
            File target = new File(root, file);
            try (OutputStream out = new FileOutputStream(target)) {
                while (count >= 0) {
                    remaining -= count;
                    if (remaining < 0) throw new IOException("模型资源超过 2 GB");
                    if (offset > 0) decode(buffer, count, key, offset);
                    out.write(buffer, 0, count);
                    offset += count;
                    count = packed.read(buffer);
                }
            } catch (IOException failure) {
                target.delete();
                throw failure;
            }
            exported.put(cacheKey, file);
            return file;
        }
    }

    static String suffix(byte[] data, int count, String kind) throws IOException {
        if (count > 0 && kind.equals("skeleton")) return text(data, count).trim().startsWith("{") ? ".json" : ".skel";
        if (count > 0 && kind.equals("atlas") && !text(data, count).contains("\0")) return ".atlas";
        if (count >= 4) {
            String magic = new String(data, 0, 4, StandardCharsets.ISO_8859_1);
            if (kind.equals("moc3") && magic.equals("MOC3")) return ".moc3";
            if (kind.equals("moc") && magic.startsWith("moc")) return ".moc";
            if (kind.equals("json") && text(data, count).trim().startsWith("{")) return ".json";
            if (kind.equals("motion3") && text(data, count).trim().startsWith("{")) return ".motion3.json";
            if (kind.equals("expression") && text(data, count).trim().startsWith("{")) return ".exp3.json";
            if (kind.equals("motion") && !text(data, count).contains("\0")) return ".mtn";
            if (kind.equals("sound")) {
                if (count >= 12 && magic.equals("RIFF") && new String(data, 8, 4, StandardCharsets.US_ASCII).equals("WAVE")) return ".wav";
                if (magic.equals("OggS")) return ".ogg";
                if (magic.equals("fLaC")) return ".flac";
                if (count >= 8 && new String(data, 4, 4, StandardCharsets.US_ASCII).equals("ftyp")) return ".m4a";
                if (magic.startsWith("ID3") || (data[0] & 255) == 255 && (data[1] & 224) == 224) return ".mp3";
            }
            if (kind.equals("texture")) {
                if (magic.equals("\u0089PNG")) return ".png";
                if ((data[0] & 255) == 255 && (data[1] & 255) == 216 && (data[2] & 255) == 255) return ".jpg";
                if (count >= 12 && magic.equals("RIFF") && new String(data, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) return ".webp";
            }
        }
        throw new IOException("模型资源格式与配置不符");
    }

    private static final class Parts {
        final boolean modern;
        final boolean spine;
        final String id;
        final JSONObject refs;
        final JSONObject groups;
        final JSONArray areas;
        final JSONArray expressions;
        final JSONArray dragParams;
        final boolean dragEnabled;
        final JSONObject interactionControllers;
        final JSONObject options;
        final JSONObject nativeOptions = new JSONObject();
        final String mocKey;
        final List<String> textures;
        private Parts(boolean modern, String id, JSONObject raw, JSONObject refs, String mocKey, List<String> textures) throws JSONException {
            this.modern = modern;
            spine = raw.optInt("type") == 9;
            this.id = id;
            this.refs = refs;
            options = raw.optJSONObject(key("Options", "options"));
            JSONObject motionGroups = refs.optJSONObject(key("Motions", "motions"));
            if (motionGroups == null) motionGroups = raw.optJSONObject(key("Motions", "motions"));
            groups = motionGroups == null ? new JSONObject() : motionGroups;
            JSONArray hitAreas = raw.optJSONArray(key("HitAreas", "hit_areas"));
            areas = hitAreas == null ? new JSONArray() : hitAreas;
            JSONArray definitions = refs.optJSONArray(key("Expressions", "expressions"));
            if (definitions == null) definitions = raw.optJSONArray(key("Expressions", "expressions"));
            expressions = definitions == null ? new JSONArray() : definitions;
            JSONObject controllers = raw.optJSONObject(key("Controllers", "controllers"));
            for (String field : modern ? List.of("ConfVer", "Type", "Bounds", "Layout", "Groups", "Controllers",
                    "AutoBreath", "ExtraMotion", "AnisoLevel") : List.of("conf_ver", "type", "bounds", "layout", "groups", "controllers",
                    "auto_breath", "extra_motion", "aniso_level")) {
                if (raw.has(field)) nativeOptions.put(field, raw.get(field));
            }
            interactionControllers = new JSONObject();
            if (controllers != null) for (String name : List.of("ParamTrigger", "AreaTrigger")) {
                String legacy = name.replace("Trigger", "_trigger").toLowerCase(Locale.ROOT);
                Object controller = controllers.opt(key(name, legacy));
                if (controller instanceof JSONObject || controller instanceof JSONArray) {
                    interactionControllers.put(name, controller);
                }
            }
            Object paramHit = controllers == null ? null : controllers.opt(key("ParamHit", "param_hit"));
            dragEnabled = !(paramHit instanceof JSONObject) || ((JSONObject) paramHit).optBoolean(key("Enabled", "enabled"), true);
            dragParams = readDragParams(raw, paramHit);
            this.mocKey = mocKey;
            this.textures = textures;
        }
        static Parts read(JSONObject model) throws Exception {
            if (model.optInt("type") == 9) {
                JSONObject options = model.optJSONObject("options");
                String id = options == null ? model.optString("id") : options.optString("id", model.optString("id"));
                return new Parts(false, id, model, model, "skeleton", List.of());
            }
            boolean modern = model.has("FileReferences");
            JSONObject refs = modern ? model.optJSONObject("FileReferences") : model;
            if (refs == null) return null;
            String moc = modern ? "Moc" : "model";
            JSONArray textures = refs.optJSONArray(modern ? "Textures" : "textures");
            if (refs.optString(moc).isEmpty() || textures == null || textures.length() == 0) return null;
            List<String> textureFiles = new ArrayList<>();
            for (int i = 0; i < textures.length(); i++) textureFiles.add(textures.getString(i));
            JSONObject options = model.optJSONObject(modern ? "Options" : "options");
            String idKey = modern ? "Id" : "id";
            String id = options == null ? model.optString(idKey) : options.optString(idKey, model.optString(idKey));
            return new Parts(modern, id, model, refs, moc, textureFiles);
        }
        String key(String modernKey, String legacyKey) { return modern ? modernKey : legacyKey; }

        private JSONArray readDragParams(JSONObject raw, Object value) {
            if (value instanceof JSONArray) return (JSONArray) value;
            if (value instanceof JSONObject) {
                JSONObject config = (JSONObject) value;
                JSONArray items = config.optJSONArray(key("Items", "items"));
                if (items != null) return items;
            }
            JSONArray items = raw.optJSONArray(key("HitParams", "hit_params"));
            return items == null ? new JSONArray() : items;
        }

        List<String> commands(String group) throws Exception {
            List<String> result = new ArrayList<>();
            JSONArray entries = groups.optJSONArray(group);
            if (entries != null) for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                result.add(entry.optString(modern ? "Command" : "command"));
                result.add(entry.optString(modern ? "PostCommand" : "post_command"));
            }
            return result;
        }
    }
}
