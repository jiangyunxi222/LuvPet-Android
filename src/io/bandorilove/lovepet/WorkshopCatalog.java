package io.bandorilove.lovepet;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class WorkshopCatalog {
    static final String ORIGIN = "https://workshop.luvpet.invalid/";
    static final String OWNER = "jiangyunxi222";
    static final List<String> LIBRARIES = List.of("Garupa", "OurNotes");
    static final int PAGE_SIZE = 24;
    private static final int MAX_CATALOG_BYTES = 512 * 1024;
    private static final Object CACHE_LOCK = new Object();

    static final class Model {
        final String key;
        final String id;
        final String library;
        final String title;
        final String group;
        final String filename;
        final long bytes;
        final Uri file;
        final Uri detail;

        Model(String id, String library, String title, String group, String filename, long bytes,
              Uri file, Uri detail) {
            this.key = library + "-" + id;
            this.id = id;
            this.library = library;
            this.title = title;
            this.group = group;
            this.filename = filename;
            this.bytes = bytes;
            this.file = file;
            this.detail = detail;
        }
    }

    private WorkshopCatalog() {}

    static Uri repository(String library) {
        return Uri.parse("https://github.com").buildUpon().appendPath(OWNER)
                .appendPath(library + "Live2D-Workshop").build();
    }

    static Uri showcase(String library) {
        return repository(library).buildUpon().appendPath("blob").appendPath("main")
                .appendPath("workshop").appendPath("SHOWCASE.md").build();
    }

    private static AtomicFile catalogCache(File cacheDir, String library) {
        return new AtomicFile(new File(cacheDir, "workshop-catalog-" + library + ".json"));
    }

    static List<Model> cached(File cacheDir, String library) {
        synchronized (CACHE_LOCK) {
            try (InputStream input = catalogCache(cacheDir, library).openRead()) {
                return decode(library, ModelStore.readBytes(input, MAX_CATALOG_BYTES));
            } catch (IOException | JSONException unavailable) {
                return List.of();
            }
        }
    }

    static List<Model> fetch(File cacheDir, String library) throws IOException, JSONException {
        Uri index = repository(library).buildUpon().appendEncodedPath("releases/latest/download/catalog.json").build();
        URL url = new URL(index.toString());
        for (int redirects = 0; redirects < 5; redirects++) {
            if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                    || (url.getPort() != -1 && url.getPort() != 443)
                    || !List.of("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
                            .contains(url.getHost())) throw new IOException("Unexpected workshop catalog host");
            HttpURLConnection request = (HttpURLConnection) url.openConnection();
            try {
                request.setInstanceFollowRedirects(false);
                request.setConnectTimeout(8000);
                request.setReadTimeout(8000);
                request.setRequestProperty("User-Agent", "LuvPet Android");
                int status = request.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = request.getHeaderField("Location");
                    if (location == null) throw new IOException("Missing workshop catalog redirect");
                    url = new URL(url, location);
                } else if (status == 200) {
                    try (InputStream input = request.getInputStream()) {
                        byte[] body = ModelStore.readBytes(input, MAX_CATALOG_BYTES);
                        List<Model> models = decode(library, body);
                        cache(cacheDir, library, body);
                        return models;
                    }
                } else throw new IOException("Workshop catalog returned HTTP " + status);
            } finally {
                request.disconnect();
            }
        }
        throw new IOException("Too many workshop catalog redirects");
    }

    private static List<Model> decode(String library, byte[] body) throws IOException, JSONException {
        return parse(library, new JSONObject(new String(body, StandardCharsets.UTF_8)));
    }

    private static void cache(File cacheDir, String library, byte[] body) {
        synchronized (CACHE_LOCK) {
            AtomicFile file = catalogCache(cacheDir, library);
            FileOutputStream output = null;
            try {
                output = file.startWrite();
                output.write(body);
                file.finishWrite(output);
            } catch (IOException unavailable) {
                if (output != null) file.failWrite(output);
            }
        }
    }

    static List<Model> parse(String library, JSONObject catalog) throws IOException, JSONException {
        String tag = catalog.getString("version");
        if (!tag.matches("v[0-9]+\\.[0-9]+\\.[0-9]+")) throw new IOException("Invalid workshop release version");
        Uri repo = repository(library);
        Uri downloads = repo.buildUpon().appendEncodedPath("releases/download").appendPath(tag).build();
        Uri articles = repo.buildUpon().appendPath("blob").build();
        Map<String, Model> models = new LinkedHashMap<>();
        JSONArray rows = catalog.getJSONArray("models");
        if (rows.length() == 0 || rows.length() > 1000) throw new IOException("Invalid workshop model count");
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String id = row.getString("id");
            String title = row.getString("name").trim();
            String group = row.getString("group").trim();
            String filename = row.getString("file");
            long bytes = row.getLong("bytes");
            if (!id.matches("[0-9a-f]{16}") || title.isEmpty() || title.length() > 200 || group.length() > 200
                    || !filename.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,159}\\.wpk")
                    || bytes <= 0 || bytes > ModelStore.MAX_BYTES) throw new IOException("Invalid workshop model");
            String sourceRef = row.optString("sourceRef", tag);
            if (!sourceRef.equals(tag) && !sourceRef.matches("[0-9a-f]{40}")) {
                throw new IOException("Invalid workshop source revision");
            }
            Uri detail = roleFile(articles.buildUpon().appendPath(sourceRef).build(), row.getString("entry"), "entry.json");
            Model model = new Model(id, library, title, group, filename, bytes,
                    downloads.buildUpon().appendPath(filename).build(), detail);
            if (models.putIfAbsent(model.key, model) != null) throw new IOException("Duplicate workshop model");
        }
        return new ArrayList<>(models.values());
    }

    private static Uri roleFile(Uri base, String file, String expectedName) throws IOException {
        String[] parts = file.split("/", -1);
        if (parts.length != 5 || !"workshop".equals(parts[0]) || !"characters".equals(parts[1])
                || !expectedName.equals(parts[4])) throw new IOException("Invalid workshop character path");
        Uri.Builder path = base.buildUpon();
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part) || part.contains("\\"))
                throw new IOException("Invalid workshop character path");
            path.appendPath(part);
        }
        return path.build();
    }

    static List<Model> filter(Map<String, List<Model>> catalog, String current, String search) {
        String[] words = search.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<Model> result = new ArrayList<>();
        for (String library : LIBRARIES) {
            if (!current.isEmpty() && !current.equals(library)) continue;
            for (Model model : catalog.getOrDefault(library, List.of())) {
                String text = (model.title + " " + model.group + " " + model.library).toLowerCase(Locale.ROOT);
                boolean matches = true;
                for (String word : words) if (!text.contains(word)) { matches = false; break; }
                if (matches) result.add(model);
            }
        }
        return result;
    }

    static String render(Context context, List<Model> models, String current, int page) throws IOException {
        AppTheme theme = new AppTheme(context);
        StringBuilder html = new StringBuilder("<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"referrer\" content=\"no-referrer\">"
                + "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none';style-src 'unsafe-inline';"
                + "img-src 'self'\"><style>");
        html.append(String.format(Locale.ROOT, ":root{--surface:#%06x;--wash:#%06x;--tint:#%06x;--ink:#%06x;--muted:#%06x;--line:#%06x;--accent:#%06x}",
                theme.surface & 0xffffff, theme.wash & 0xffffff, theme.tint & 0xffffff, theme.ink & 0xffffff,
                theme.muted & 0xffffff, theme.line & 0xffffff, theme.accent & 0xffffff));
        try (InputStream input = context.getAssets().open("workshop-results.css")) {
            html.append(new String(ModelStore.readBytes(input, 32_000), StandardCharsets.UTF_8));
        }
        html.append("</style><nav class=\"libraries\" aria-label=\"工坊角色库\">");
        tab(html, "", "全部", current);
        for (String library : LIBRARIES) tab(html, library, library, current);
        html.append("</nav><main class=\"results\">");
        int start = (page - 1) * PAGE_SIZE;
        for (int i = start; i < Math.min(start + PAGE_SIZE, models.size()); i++) {
            Model model = models.get(i);
            String title = TextUtils.htmlEncode(model.title);
            html.append("<article class=\"work\"><a class=\"cover\" tabindex=\"-1\" aria-hidden=\"true\" href=\"detail?id=")
                    .append(model.key).append("\"><img alt=\"\" loading=\"lazy\" decoding=\"async\" width=\"320\" height=\"320\" data-thumbnail=\"")
                    .append(model.key).append("\"></a>")
                    .append("<a class=\"title\" href=\"detail?id=").append(model.key).append("\">").append(title).append("</a>")
                    .append("<p class=\"size\">").append(TextUtils.htmlEncode(model.group)).append("<br>")
                    .append(TextUtils.htmlEncode(Formatter.formatShortFileSize(context, model.bytes))).append("</p>")
                    .append("<a class=\"action\" href=\"download?id=").append(model.key)
                    .append("\" aria-label=\"下载 ").append(title).append("\">下载</a></article>");
        }
        html.append("</main>");
        if (models.isEmpty()) html.append("<p class=\"empty\">没有符合条件的角色</p>");
        if (page > 1 || start + PAGE_SIZE < models.size()) {
            html.append("<nav class=\"pagination\" aria-label=\"分页\">");
            if (page > 1) html.append("<a href=\"page?p=").append(page - 1).append("\">上一页</a>");
            html.append("<span>第 ").append(page).append(" 页</span>");
            if (start + PAGE_SIZE < models.size()) html.append("<a href=\"page?p=").append(page + 1).append("\">下一页</a>");
            html.append("</nav>");
        }
        return html.append("</html>").toString();
    }

    private static void tab(StringBuilder html, String key, String title, String current) {
        html.append("<a href=\"library?name=").append(key).append('"');
        if (current.equals(key)) html.append(" aria-current=\"true\"");
        html.append('>').append(title).append("</a>");
    }
}
