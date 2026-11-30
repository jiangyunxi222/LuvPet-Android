package io.bandorilove.lovepet;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Exposes the playable assets already extracted from a ViewerEX package. */
final class ViewerWorkbench {
    private static final int EXPRESSION_LIMIT = 1024 * 1024;
    private static final int EXPRESSION_INDEX = 1;
    private static final int ACTION_LABEL_INDEX = 1;
    private static final Pattern ATTACH = Pattern.compile("\\s*add_submodel\\s+(\\S+)\\s+-?[0-9]+\\s*;?\\s*");
    private static final Pattern COSTUME_NUMBER = Pattern.compile("equal ([1-9][0-9]{0,5})");
    private static final String RECOVERED_CATALOG = "plain/anchored-workbench-v1.json";

    private ViewerWorkbench() {}

    static JSONObject build(File folder, String title, String identity, Map<String, String> listed,
            JSONObject graph, String root, String initial) throws Exception {
        return build(folder, title, identity, listed, graph, root, initial, false);
    }

    private static JSONObject build(File folder, String title, String identity, Map<String, String> listed,
            JSONObject graph, String root, String initial, boolean recovery) throws Exception {
        Set<String> models = new LinkedHashSet<>();
        models.add(initial);
        models.addAll(listed.keySet());
        JSONObject anchor = graph.getJSONObject(root);
        String carrier = anchor.optString("id");
        Map<String, Integer> attached = new LinkedHashMap<>();
        if (carrier.contains("l2d_carrier_")) {
            List<String> children = new ArrayList<>();
            for (Iterator<String> names = graph.keys(); names.hasNext();) {
                String name = names.next();
                String id = graph.getJSONObject(name).optString("id");
                if (id.startsWith(carrier + "_costume_") && !id.endsWith("_menu") && !id.endsWith("_hits")) children.add(name);
            }
            children.sort(Comparator.comparing(name -> graph.optJSONObject(name).optString("id")));
            models.addAll(children);
            if (!root.equals(initial)) models.remove(root);
        } else if (root.equals(initial)) {
            attached = attachedCostumes(anchor, graph);
            if (!attached.isEmpty()) models = attached.keySet();
        }
        if (recovery && attached.isEmpty()) return null;
        JSONArray costumes = new JSONArray(), voices = new JSONArray();
        Map<String, JSONObject> sounds = new LinkedHashMap<>();
        for (String key : models) {
            JSONObject record = graph.optJSONObject(key);
            if (record == null || record.optString("id").endsWith("_menu")) continue;
            boolean modern = record.getBoolean("modern");
            String textureKey = modern ? "Textures" : "textures";
            JSONObject model = record.getJSONObject("model");
            if (!model.has(textureKey)) continue;
            int number = costumes.length() + 1;
            JSONObject resources = record.getJSONObject("resources");
            JSONObject groups = record.getJSONObject("groups");
            JSONArray actions = new JSONArray(), expressions = new JSONArray();
            Set<String> motionFiles = new HashSet<>(), expressionFiles = new HashSet<>(), usedSounds = new HashSet<>();
            JSONObject refs = new JSONObject();
            for (Iterator<String> fields = model.keys(); fields.hasNext();) {
                String field = fields.next();
                if (field.equals(textureKey)) {
                    JSONArray textures = model.getJSONArray(field), paths = new JSONArray();
                    for (int t = 0; t < textures.length(); t++) paths.put("plain/" + textures.getString(t));
                    refs.put(field, paths);
                } else refs.put(field, "plain/" + model.getString(field));
            }
            String fileKey = modern ? "File" : "file", nameKey = modern ? "Name" : "name";
            String idle = modern ? "Idle" : "idle";
            for (String group : orderedGroups(groups)) {
                if ("start".equalsIgnoreCase(group)) continue;
                JSONArray rows = groups.optJSONArray(group);
                if (rows == null) continue;
                for (int i = 0; i < Math.min(rows.length(), 512); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    String motion = resources.optString(row.optString(fileKey));
                    if (!motion.isEmpty() && idle.equalsIgnoreCase(group)) {
                        if (!refs.has(modern ? "Motions" : "motions")) {
                            refs.put(modern ? "Motions" : "motions", new JSONObject().put(idle,
                                new JSONArray().put(new JSONObject().put(fileKey, "plain/" + motion))));
                        }
                    } else if (!motion.isEmpty() && motionFiles.add(motion)) {
                        int id = actions.length();
                        String label = actionLabel(row.optString(nameKey), group, i, rows.length(), id);
                        JSONObject action = track(id, number + "-action", label, motion);
                        double duration = row.optDouble(modern ? "MotionDuration" : "motion_duration", 0) / 1000;
                        actions.put(action.put("categories", new JSONArray()).put("duration", Double.isFinite(duration) && duration > 0 ? duration : 1)
                                .put("fadeIn", fade(row, modern, "FadeIn", "fade_in"))
                                .put("fadeOut", fade(row, modern, "FadeOut", "fade_out")));
                    }
                    String sound = resources.optString(row.optString(modern ? "Sound" : "sound"));
                    if (sound.isEmpty() || !usedSounds.add(sound)) continue;
                    JSONObject voice = sounds.get(sound);
                    if (voice == null) {
                        String caption = row.optString(modern ? "Text" : "text");
                        int id = voices.length();
                        voice = track(id, "voice", indexedLabel(caption, "语音", id), sound)
                                .put("caption", caption).put("costumeIds", new JSONArray());
                        sounds.put(sound, voice);
                        voices.put(voice);
                    }
                    voice.getJSONArray("costumeIds").put(number);
                }
            }
            JSONArray definitions = record.getJSONArray("expressions");
            for (int i = 0; i < Math.min(definitions.length(), 512); i++) {
                JSONObject row = definitions.optJSONObject(i);
                if (row == null) continue;
                String file = resources.optString(row.optString(fileKey));
                if (!file.isEmpty() && expressionFiles.add(file)) {
                    int id = expressions.length();
                    expressions.put(track(id, number + "-expression", indexedLabel(row.optString(nameKey), "表情", id), file));
                }
            }
            String file = "plain/workbench-" + number + (modern ? ".model3.json" : ".model.json");
            String label = listed.get(key);
            if (label == null || label.isBlank() || "costume".equalsIgnoreCase(label)) {
                label = "衣装 " + attached.getOrDefault(key, number);
            }
            JSONObject preview = modern ? new JSONObject().put("Version", 3).put("FileReferences", refs) : refs;
            if (recovery) publishJson(new File(folder, file), preview);
            else ModelStore.writeJson(new File(folder, file), preview);
            JSONObject costume = new JSONObject().put("id", number).put("flag", "viewer-costume-" + number).put("name", label)
                    .put("viewerKey", attached.isEmpty() ? key : root).put("cubism3", modern).put("file", file)
                    .put("actions", actions).put("expressions", expressions);
            if (!attached.isEmpty()) costume.put("viewerActor", key).put("viewerCostumeNumber", attached.get(key));
            costumes.put(costume);
        }
        if (costumes.length() == 0) return null;
        String id = "viewer_" + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
        JSONObject catalog = new JSONObject().put("id", id).put("name", title)
                .put("game", "Live2D").put("group", "ViewerEX")
                .put("motionFadePolicy", "source").put("costumes", costumes).put("voices", voices);
        JSONObject session = new JSONObject().put("catalog", catalog).put("limited", false).put("viewerPackage", true)
                .put("viewerActionLabels", ACTION_LABEL_INDEX);
        validateExpressions(folder, session);
        JSONObject first = costumes.getJSONObject(0);
        if (costumes.length() == 1 && voices.length() == 0 && first.getJSONArray("actions").length() == 0
                && first.getJSONArray("expressions").length() == 0) return null;
        return session;
    }

    static void recoverAttachedWorkbench(File folder, JSONObject session) throws Exception {
        if (!session.optBoolean("limited") || !session.optBoolean("workshopBase")) return;
        JSONObject old = session.getJSONObject("catalog");
        if (old.getJSONArray("costumes").getJSONObject(0).optBoolean("spine")) return;
        File cache = new File(folder, RECOVERED_CATALOG);
        JSONObject catalog;
        if (cache.isFile()) {
            catalog = readJson(cache);
        } else {
            File graph = new File(folder, "plain/viewer.json");
            if (!graph.isFile()) return;
            JSONObject descriptor = readJson(graph);
            String root = descriptor.getString("root"), initial = descriptor.getString("initial");
            JSONObject models = descriptor.getJSONObject("models");
            if (!root.equals(initial) || attachedCostumes(models.getJSONObject(root), models).isEmpty()) return;
            String title = old.getString("name");
            String identity = WorkshopPackage.savedIdentity(folder, title);
            if (identity == null) return;
            JSONObject recovered = build(folder, title, identity, Map.of(), models, root, initial, true);
            if (recovered == null) return;
            catalog = recovered.getJSONObject("catalog");
            publishJson(cache, catalog);
        }
        session.put("catalog", catalog).put("limited", false)
                .put("viewerExpressionIndex", EXPRESSION_INDEX).put("viewerRecoveredWorkbench", true);
    }

    private static JSONObject readJson(File source) throws IOException, JSONException {
        try (FileInputStream input = new FileInputStream(source)) {
            return new JSONObject(new String(ModelStore.readBytes(input, ModelStore.JSON_LIMIT), StandardCharsets.UTF_8));
        }
    }

    private static void publishJson(File output, JSONObject data) throws IOException {
        File pending = File.createTempFile(".workbench-", ".tmp", output.getParentFile());
        try {
            ModelStore.writeJson(pending, data);
            Files.move(pending.toPath(), output.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(pending.toPath());
        }
    }

    private static Map<String, Integer> attachedCostumes(JSONObject anchor, JSONObject graph) throws JSONException {
        boolean modern = anchor.getBoolean("modern");
        JSONObject groups = anchor.getJSONObject("groups");
        String restore = null;
        JSONArray start = null;
        for (Iterator<String> names = groups.keys(); names.hasNext();) {
            String name = names.next();
            if (name.equalsIgnoreCase("restore_costume")) restore = name;
            if (name.equalsIgnoreCase("start")) start = groups.optJSONArray(name);
        }
        JSONArray rows = restore == null ? null : groups.optJSONArray(restore);
        if (rows == null || start == null) return Map.of();
        boolean startsWithOutfit = false;
        for (int i = 0; i < Math.min(512, start.length()); i++) {
            JSONObject row = start.optJSONObject(i);
            if (row != null && restore.equalsIgnoreCase(row.optString(modern ? "NextMtn" : "next_mtn"))) {
                startsWithOutfit = true;
                break;
            }
        }
        if (!startsWithOutfit) return Map.of();
        Map<Integer, String> routes = new TreeMap<>();
        JSONObject links = anchor.getJSONObject("links");
        for (int i = 0; i < Math.min(512, rows.length()); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            Matcher attach = ATTACH.matcher(row.optString(modern ? "Command" : "command"));
            JSONArray rules = row.optJSONArray(modern ? "VarFloats" : "var_floats");
            if (!attach.matches() || rules == null) continue;
            String key = links.optString(attach.group(1), attach.group(1));
            JSONObject target = graph.optJSONObject(key);
            if (target == null || target.optString("id").endsWith("_menu")) continue;
            JSONArray textures = target.getJSONObject("model").optJSONArray(target.getBoolean("modern") ? "Textures" : "textures");
            if (textures == null || textures.length() == 0) continue;
            for (int j = 0; j < rules.length(); j++) {
                JSONObject rule = rules.optJSONObject(j);
                if (rule == null || !"selected_costume".equals(rule.optString(modern ? "Name" : "name"))
                        || rule.optInt(modern ? "Type" : "type", -1) != 0) continue;
                Matcher number = COSTUME_NUMBER.matcher(rule.optString(modern ? "Code" : "code"));
                if (number.matches() && routes.putIfAbsent(Integer.parseInt(number.group(1)), key) != null) return Map.of();
            }
        }
        if (routes.size() < 2 || new HashSet<>(routes.values()).size() != routes.size()) return Map.of();
        Map<String, Integer> costumeNumbers = new LinkedHashMap<>();
        routes.forEach((number, key) -> costumeNumbers.put(key, number));
        return costumeNumbers;
    }

    static void validateExpressions(File folder, JSONObject session) throws JSONException {
        if (!session.optBoolean("viewerPackage") || session.optBoolean("limited")
                || session.optInt("viewerExpressionIndex") >= EXPRESSION_INDEX) return;
        JSONArray costumes = session.getJSONObject("catalog").getJSONArray("costumes");
        Map<String, String> formats = new HashMap<>();
        for (int i = 0; i < costumes.length(); i++) {
            JSONObject costume = costumes.getJSONObject(i);
            JSONArray listed = costume.optJSONArray("expressions");
            if (listed == null) continue;
            JSONArray verified = new JSONArray();
            String expected = costume.optBoolean("cubism3") ? ".exp3.json" : ".exp.json";
            for (int j = 0; j < listed.length(); j++) {
                JSONObject expression = listed.optJSONObject(j);
                if (expression == null) continue;
                String file = expression.optString("file");
                String actual = formats.computeIfAbsent(file, path -> expressionFormat(folder, path));
                if (expected.equals(actual)) verified.put(expression);
            }
            // Retain each track ID and favorite flag from the imported catalog.
            costume.put("expressions", verified);
        }
        session.put("viewerExpressionIndex", EXPRESSION_INDEX);
    }

    static void restoreActionLabels(File folder, JSONObject session) throws IOException, JSONException {
        if (!session.optBoolean("viewerPackage") || session.optBoolean("limited")
                || session.optInt("viewerActionLabels") >= ACTION_LABEL_INDEX) return;
        JSONArray costumes = session.getJSONObject("catalog").getJSONArray("costumes");
        JSONObject models = null;
        for (int i = 0; i < costumes.length(); i++) {
            JSONObject costume = costumes.getJSONObject(i);
            JSONArray actions = costume.optJSONArray("actions");
            if (actions == null || actions.length() == 0) continue;
            String key = costume.optString("viewerActor", costume.optString("viewerKey"));
            if (key.isEmpty()) continue;
            Map<String, String> names = null;
            for (int j = 0; j < actions.length(); j++) {
                JSONObject action = actions.optJSONObject(j);
                if (action == null) continue;
                int id = action.optInt("id", -1);
                if (id < 0 || !indexedLabel("", "动作", id).equals(action.optString("name"))) continue;
                if (names == null) {
                    if (models == null) models = readJson(new File(folder, "plain/viewer.json")).getJSONObject("models");
                    names = actionLabelsByFile(models.optJSONObject(key));
                }
                String label = names.get(action.optString("file"));
                if (label != null) action.put("name", label);
            }
        }
        session.put("viewerActionLabels", ACTION_LABEL_INDEX);
    }

    private static Map<String, String> actionLabelsByFile(JSONObject record) throws JSONException {
        Map<String, String> labels = new HashMap<>();
        if (record == null) return labels;
        boolean modern = record.getBoolean("modern");
        String fileKey = modern ? "File" : "file", nameKey = modern ? "Name" : "name";
        JSONObject groups = record.getJSONObject("groups"), resources = record.getJSONObject("resources");
        for (String group : orderedGroups(groups)) {
            if (group.isBlank() || "start".equalsIgnoreCase(group) || "idle".equalsIgnoreCase(group)) continue;
            JSONArray rows = groups.optJSONArray(group);
            if (rows == null) continue;
            for (int i = 0; i < Math.min(rows.length(), 512); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String motion = resources.optString(row.optString(fileKey));
                if (!motion.isEmpty()) labels.putIfAbsent("plain/" + motion, actionLabel(row.optString(nameKey), group, i, rows.length(), 0));
            }
        }
        return labels;
    }

    private static String expressionFormat(File folder, String path) {
        if (!path.startsWith("plain/")) return "";
        try (FileInputStream input = new FileInputStream(new File(folder, ModelStore.relative(path)))) {
            JSONObject data = new JSONObject(new String(ModelStore.readBytes(input, EXPRESSION_LIMIT), StandardCharsets.UTF_8));
            if (data.optJSONArray("params") != null) return ".exp.json";
            JSONArray parameters = data.optJSONArray("Parameters");
            if (parameters == null) return "";
            if ("Live2D Expression".equals(data.optString("Type"))) return ".exp3.json";
            if (parameters.length() == 0) return "";
            for (int i = 0; i < parameters.length(); i++) {
                JSONObject parameter = parameters.optJSONObject(i);
                if (parameter == null || !parameter.has("Id") || !parameter.has("Value")) return "";
            }
            return ".exp3.json";
        } catch (IOException | JSONException | StackOverflowError invalid) {
            return "";
        }
    }

    private static List<String> orderedGroups(JSONObject groups) {
        List<String> order = new ArrayList<>();
        groups.keys().forEachRemaining(order::add);
        Collections.sort(order);
        return order;
    }

    private static boolean genericLabel(String label) {
        return label.isBlank() || label.matches("(?i)(?:(?:motion|exp)_[0-9]+|source_[a-f0-9]+)");
    }

    private static String indexedLabel(String label, String type, int index) {
        return genericLabel(label) ? type + " " + (index + 1) : label;
    }

    private static String actionLabel(String name, String group, int index, int count, int id) {
        if (!genericLabel(name)) return name;
        if (group.isBlank()) return indexedLabel(name, "动作", id);
        return count == 1 ? group : group + " · " + String.format(Locale.ROOT, "%02d", index + 1);
    }

    private static JSONObject track(int id, String scope, String name, String file) throws JSONException {
        return new JSONObject().put("id", id).put("name", name).put("flag", "viewer-" + scope + "-" + id)
                .put("file", "plain/" + file);
    }

    private static long fade(JSONObject row, boolean modern, String modernKey, String legacyKey) {
        double value = modern ? row.optDouble(modernKey + "Time", Double.NaN) * 1000 : Double.NaN;
        if (!Double.isFinite(value)) value = row.optDouble(modern ? modernKey : legacyKey, 1000);
        return Double.isFinite(value) && value >= 0 ? Math.round(value) : 1000;
    }
}
