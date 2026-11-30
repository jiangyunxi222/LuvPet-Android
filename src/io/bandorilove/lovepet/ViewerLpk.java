package io.bandorilove.lovepet;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Writes the ViewerEX view of the same unecrypted model resources shared with LuvPet. */
final class ViewerLpk {
    private static final String TRANSPARENT = "lp-viewer-transparent.png";
    private static final String MODEL = "model/";
    private static final Pattern MODEL_ENTRY = Pattern.compile("lp-viewer-[0-9]+\\.model3?\\.json");
    private static final Pattern COMMAND = Pattern.compile(
            "^((?:(?:add_submodel|remove_submodel|change_cos|change_model|start_mtn|set_exp)\\s+|replace_tex\\s+\\d+\\s+))((?:\\\\ |[^\\s;])+)(.*)$");

    private ViewerLpk() {}

    static Map<String, byte[]> entries(File folder, JSONObject session, Map<String, File> files) throws Exception {
        Map<String, byte[]> result = new LinkedHashMap<>();
        JSONObject catalog = session.getJSONObject("catalog");
        JSONArray costumes = catalog.getJSONArray("costumes"), listed = new JSONArray();
        if (session.optBoolean("viewerPackage")) {
            JSONObject graph = read(new File(folder, "plain/viewer.json"));
            JSONObject models = graph.getJSONObject("models");
            Map<String, String> names = new LinkedHashMap<>();
            for (Iterator<String> keys = models.keys(); keys.hasNext();) {
                String key = keys.next();
                names.put(key, modelName(names.size(), models.getJSONObject(key).getBoolean("modern")));
            }
            for (Map.Entry<String, String> entry : names.entrySet()) {
                JSONObject record = models.getJSONObject(entry.getKey());
                JSONObject model = viewerModel(record, names, files);
                JSONObject refs = record.getBoolean("modern") ? model.getJSONObject("FileReferences") : model;
                String textures = record.getBoolean("modern") ? "Textures" : "textures";
                if (model.optInt("type") != 9 && !refs.has(textures)) {
                    refs.put(textures, new JSONArray().put(TRANSPARENT));
                    result.putIfAbsent(TRANSPARENT, Base64.decode(
                            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGNgAAIAAAUAAXpeqz8AAAAASUVORK5CYII=", Base64.DEFAULT));
                }
                result.put(entry.getValue(), bytes(model));
            }
            String root = names.get(graph.getString("root"));
            if (root == null) throw new IOException("缺少 ViewerEX 模型入口");
            listed.put(outfit(catalog.getString("name"), root));
            if (!graph.getString("root").equals(graph.getString("initial"))) {
                // A carrier's own menu switches its children; it is one native costume entry.
                costumes = new JSONArray();
            }
            for (int i = 0; i < costumes.length(); i++) {
                JSONObject costume = costumes.getJSONObject(i);
                String path = names.get(costume.optString("viewerKey"));
                if (path != null && !root.equals(path)) listed.put(outfit(costume.getString("name"), path));
            }
        } else {
            for (int i = 0; i < costumes.length(); i++) {
                JSONObject costume = costumes.getJSONObject(i);
                String source = ModelStore.safe(costume.getString("file"));
                boolean modern = costume.getBoolean("cubism3");
                JSONObject model = read(new File(folder, source));
                JSONObject refs = modern ? model.getJSONObject("FileReferences") : model;
                rewriteModelRefs(refs, modern, source.startsWith("plain/") ? "plain/" : "", files);
                result.put(modelName(i, modern), bytes(model));
                listed.put(outfit(costume.getString("name"), modelName(i, modern)));
            }
        }
        if (listed.length() == 0) throw new IOException("没有可导出的 ViewerEX 模型");
        String name = catalog.getString("name");
        String identity = catalog.optString("id", name);
        long id = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).getMostSignificantBits();
        JSONObject index = new JSONObject().put("type", "STD2_0").put("encrypt", "false").put("version", "1.0")
                .put("id", Long.toString(id & ((1L << 60) - 1))).put("name", name)
                .put("list", new JSONArray().put(new JSONObject().put("id", "").put("character", name)
                        .put("avatar", "").put("costume", listed)));
        result.put(ViewerPackage.LPK_METADATA, bytes(index));
        return result;
    }

    private static JSONObject viewerModel(JSONObject record, Map<String, String> names, Map<String, File> files) throws Exception {
        boolean modern = record.getBoolean("modern");
        JSONObject refs = record.getJSONObject("model");
        boolean spine = refs.optInt("type") == 9;
        if (spine) {
            refs = ViewerPackage.mapSpineAssets(refs, (path, kind) -> modelAsset(path, "plain/", files));
        } else {
            rewriteModelRefs(refs, modern, "plain/", files);
        }
        JSONObject resources = record.getJSONObject("resources");
        JSONObject links = record.optJSONObject("links");
        JSONObject groups = record.getJSONObject("groups");
        for (Iterator<String> keys = groups.keys(); keys.hasNext();) {
            JSONArray rows = groups.optJSONArray(keys.next());
            if (rows == null) continue;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                if (!spine) rewriteTrack(row, modern ? "File" : "file", resources);
                rewriteTrack(row, modern ? "Sound" : "sound", resources);
                for (String key : modern ? List.of("Command", "PostCommand") : List.of("command", "post_command")) {
                    if (row.has(key)) row.put(key, rewriteCommand(row.getString(key), links, resources, names));
                }
            }
        }
        JSONArray expressions = record.getJSONArray("expressions");
        for (int i = expressions.length() - 1; i >= 0; i--) {
            JSONObject expression = expressions.getJSONObject(i);
            String file = modern ? "File" : "file";
            rewriteTrack(expression, file, resources);
            if (!expression.has(file)) expressions.remove(i);
        }
        refs.put(modern ? "Motions" : "motions", groups).put(modern ? "Expressions" : "expressions", expressions);
        JSONObject nativeOptions = record.optJSONObject("nativeOptions");
        String controllerKey = modern ? "Controllers" : "controllers";
        JSONObject controllers = nativeOptions == null ? null : nativeOptions.optJSONObject(controllerKey);
        if (controllers == null) controllers = record.optJSONObject("controllers");
        if (controllers == null) controllers = new JSONObject();
        if (!modern) {
            for (String name : List.of("ParamTrigger", "AreaTrigger")) {
                if (controllers.has(name)) controllers.put(name.replace("Trigger", "_trigger").toLowerCase(java.util.Locale.ROOT),
                        controllers.remove(name));
            }
        }
        JSONArray drag = record.optJSONArray("dragParams");
        if (drag != null && drag.length() > 0) {
            controllers.put(modern ? "ParamHit" : "param_hit", new JSONObject()
                    .put(modern ? "Enabled" : "enabled", record.optBoolean("dragEnabled", true))
                    .put(modern ? "Items" : "items", drag));
        }
        JSONObject model = modern ? new JSONObject().put("Version", 3).put("FileReferences", refs) : refs;
        if (spine) model.put("id", record.optString("id"));
        else if (!modern) model.put("version", "Sample 1.0.0");
        if (nativeOptions != null) for (Iterator<String> keys = nativeOptions.keys(); keys.hasNext();) {
            String key = keys.next();
            model.put(key, nativeOptions.get(key));
        }
        return model.put(modern ? "HitAreas" : "hit_areas", record.getJSONArray("areas"))
                .put(modern ? "Options" : "options", record.optJSONObject("options"))
                .put(controllerKey, controllers);
    }

    private static void rewriteModelRefs(JSONObject refs, boolean modern, String prefix, Map<String, File> files) throws Exception {
        for (String key : modern ? List.of("Moc", "Physics", "Pose") : List.of("model", "physics", "pose")) {
            if (refs.has(key)) refs.put(key, modelAsset(refs.getString(key), prefix, files));
        }
        String key = modern ? "Textures" : "textures";
        JSONArray textures = refs.optJSONArray(key);
        if (textures != null) for (int i = 0; i < textures.length(); i++) {
            textures.put(i, modelAsset(textures.getString(i), prefix, files));
        }
        JSONObject motions = refs.optJSONObject(modern ? "Motions" : "motions");
        if (motions != null) for (Iterator<String> keys = motions.keys(); keys.hasNext();) {
            JSONArray rows = motions.optJSONArray(keys.next());
            if (rows == null) continue;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                for (String field : modern ? List.of("File", "Sound") : List.of("file", "sound")) {
                    if (row.has(field)) row.put(field, modelAsset(row.getString(field), prefix, files));
                }
            }
        }
        JSONArray expressions = refs.optJSONArray(modern ? "Expressions" : "expressions");
        if (expressions != null) for (int i = 0; i < expressions.length(); i++) {
            JSONObject expression = expressions.optJSONObject(i);
            String file = modern ? "File" : "file";
            if (expression != null && expression.has(file)) expression.put(file, modelAsset(expression.getString(file), prefix, files));
        }
    }

    private static String modelAsset(String value, String prefix, Map<String, File> files) throws IOException {
        String name = ModelStore.relative(value);
        if (!prefix.isEmpty() && !name.startsWith(prefix)) name = prefix + name;
        String path = MODEL + name;
        if (!files.containsKey(path)) throw new IOException("ViewerEX 模型素材缺失：" + name);
        return path;
    }

    private static void rewriteTrack(JSONObject row, String field, JSONObject resources) throws Exception {
        if (!row.has(field)) return;
        String saved = resources.optString(row.optString(field));
        if (saved.isEmpty()) row.remove(field);
        else row.put(field, MODEL + "plain/" + saved);
    }

    private static String rewriteCommand(String value, JSONObject links, JSONObject resources, Map<String, String> models) {
        String[] commands = value.split(";", -1);
        for (int i = 0; i < commands.length; i++) {
            Matcher match = COMMAND.matcher(commands[i].stripLeading());
            if (!match.matches()) continue;
            String operation = match.group(1), target = match.group(2).replace("\\ ", " ");
            String replacement = operation.startsWith("replace_tex") || operation.startsWith("set_exp")
                    ? resources.has(target) ? MODEL + "plain/" + resources.optString(target) : null
                    : models.get(links == null ? target : links.optString(target, target));
            if (replacement != null) commands[i] = operation + replacement + match.group(3);
        }
        return String.join(";", commands);
    }

    private static String modelName(int number, boolean modern) { return "lp-viewer-" + number + (modern ? ".model3.json" : ".model.json"); }
    private static JSONObject outfit(String name, String path) throws Exception { return new JSONObject().put("name", name).put("path", path); }
    private static byte[] bytes(JSONObject object) { return object.toString().getBytes(StandardCharsets.UTF_8); }
    private static JSONObject read(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file)) {
            return new JSONObject(new String(ModelStore.readBytes(input, ModelStore.JSON_LIMIT), StandardCharsets.UTF_8));
        }
    }

    static boolean isEntry(String name) {
        return name.equals(ViewerPackage.LPK_METADATA) || name.equals(TRANSPARENT) || MODEL_ENTRY.matcher(name).matches();
    }

    static void validate(ModelStore.ZipSource source) throws Exception {
        JSONObject index = source.object(ViewerPackage.LPK_METADATA);
        if (!"STD2_0".equals(index.optString("type")) || !"false".equals(index.optString("encrypt"))) {
            throw new IOException("分享 LPK 缺少标准 ViewerEX 索引");
        }
        JSONArray listed = index.getJSONArray("list").getJSONObject(0).getJSONArray("costume");
        if (listed.length() == 0) throw new IOException("分享 LPK 缺少 ViewerEX 模型入口");
        for (int i = 0; i < listed.length(); i++) {
            String path = listed.getJSONObject(i).getString("path");
            if (!MODEL_ENTRY.matcher(path).matches() || !source.has(path)) throw new IOException("分享 LPK 的 ViewerEX 模型入口无效");
        }
    }
}
