package io.bandorilove.lovepet;

import android.content.res.AssetManager;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;

import org.json.JSONException;
import org.json.JSONObject;

final class WorkshopThumbnail {
    private static final int MAX_IMAGE_BYTES = 48 * 1024;
    private static final int MAX_IMAGE_EDGE = 384;
    private static final int MAX_INDEX_BYTES = 48 * 1024;
    private static final int MAX_ETAG_BYTES = 256;
    private static final byte[] TRANSPARENT =
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"320\" height=\"320\"/>"
                    .getBytes(StandardCharsets.UTF_8);
    private final WorkshopThumbnailCache cache;

    static final class Index {
        final Map<String, String> revisions;
        final String etag;

        Index(Map<String, String> revisions, String etag) {
            this.revisions = Map.copyOf(revisions);
            this.etag = etag;
        }
    }

    WorkshopThumbnail(File cacheDir) {
        cache = new WorkshopThumbnailCache(cacheDir);
    }

    static WebResourceResponse placeholder(AssetManager assets) {
        try {
            return response("image/svg+xml", assets.open("favicon.svg"));
        } catch (IOException unavailable) {
            return transparent();
        }
    }

    private static Uri base(String library) {
        return Uri.parse("https://raw.githubusercontent.com").buildUpon()
                .appendPath(WorkshopCatalog.OWNER).appendPath(WorkshopCatalog.repository(library).getLastPathSegment())
                .appendEncodedPath("main/workshop/thumbnails").build();
    }

    Index fetchIndex(String library, Index cached) {
        HttpURLConnection request = null;
        try {
            request = open(base(library).buildUpon().appendPath("index.json").build());
            request.setRequestProperty("Cache-Control", "no-cache");
            if (!cached.etag.isEmpty()) request.setRequestProperty("If-None-Match", cached.etag);
            if (request.getResponseCode() != HttpURLConnection.HTTP_OK
                    || request.getContentLengthLong() > MAX_INDEX_BYTES) return cached;
            try (InputStream input = request.getInputStream()) {
                byte[] body = ModelStore.readBytes(input, MAX_INDEX_BYTES);
                JSONObject entries = new JSONObject(new String(body, StandardCharsets.UTF_8));
                Index current = new Index(parseIndex(entries), validEtag(request.getHeaderField("ETag")));
                JSONObject snapshot = new JSONObject().put("etag", current.etag).put("images", entries);
                cache.write(library + "-index-response.json", snapshot.toString().getBytes(StandardCharsets.UTF_8));
                return current;
            }
        } catch (IOException | JSONException unavailable) {
            return cached;
        } finally {
            if (request != null) request.disconnect();
        }
    }

    Index cachedIndex(String library) {
        byte[] snapshot = cache.read(library + "-index-response.json", MAX_INDEX_BYTES + MAX_ETAG_BYTES * 2 + 32);
        try {
            if (snapshot != null) {
                JSONObject cached = new JSONObject(new String(snapshot, StandardCharsets.UTF_8));
                return new Index(parseIndex(cached.getJSONObject("images")), validEtag(cached.optString("etag")));
            }
            byte[] previous = cache.read(library + "-index.json", MAX_INDEX_BYTES);
            if (previous != null) {
                return new Index(parseIndex(new JSONObject(new String(previous, StandardCharsets.UTF_8))), "");
            }
        } catch (JSONException unavailable) {
            // An unreadable index is replaced by a successful refresh.
        }
        return new Index(Map.of(), "");
    }

    private static String validEtag(String value) {
        return value != null && value.length() <= MAX_ETAG_BYTES && value.matches("(W/)?\"[!#-~]*\"")
                ? value : "";
    }

    private static Map<String, String> parseIndex(JSONObject index) throws JSONException {
        if (index.length() > 1000) throw new JSONException("Too many workshop thumbnails");
        Map<String, String> result = new HashMap<>();
        var ids = index.keys();
        while (ids.hasNext()) {
            String id = ids.next();
            String revision = index.getString(id);
            if (!id.matches("[0-9a-f]{16}") || !revision.matches("[0-9a-f]{16}")) {
                throw new JSONException("Invalid workshop thumbnail revision");
            }
            result.put(id, revision);
        }
        return result;
    }

    WebResourceResponse load(WorkshopCatalog.Model model, String revision) {
        if (model == null || revision == null || !revision.matches("[0-9a-f]{16}")) return transparent();
        String asset = model.id + "-" + revision + ".webp";
        byte[] data = fetchImage(model.library, asset, revision);
        if (data == null) data = cache.previousImage(model.key + "-", MAX_IMAGE_BYTES);
        return data == null ? transparent() : response("image/webp", new ByteArrayInputStream(data));
    }

    private byte[] fetchImage(String library, String asset, String revision) {
        String key = library + "-" + asset;
        byte[] cached = cache.read(key, MAX_IMAGE_BYTES);
        if (cached != null) return cached;
        HttpURLConnection request = null;
        try {
            request = open(base(library).buildUpon().appendPath(asset).build());
            if (request.getResponseCode() != 200 || request.getContentLengthLong() > MAX_IMAGE_BYTES) return null;
            try (InputStream input = request.getInputStream()) {
                byte[] data = ModelStore.readBytes(input, MAX_IMAGE_BYTES);
                if (!revision.equals(revisionOf(data))) return null;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                if (!"image/webp".equals(bounds.outMimeType) || bounds.outWidth < 1 || bounds.outHeight < 1
                        || bounds.outWidth > MAX_IMAGE_EDGE || bounds.outHeight > MAX_IMAGE_EDGE) return null;
                cache.write(key, data);
                return data;
            }
        } catch (IOException unavailable) {
            return null;
        } finally {
            if (request != null) request.disconnect();
        }
    }

    private static HttpURLConnection open(Uri uri) throws IOException {
        HttpURLConnection request = (HttpURLConnection) new URL(uri.toString()).openConnection();
        request.setInstanceFollowRedirects(false);
        request.setConnectTimeout(2500);
        request.setReadTimeout(2500);
        request.setRequestProperty("User-Agent", "LuvPet Android");
        return request;
    }

    private static String revisionOf(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder revision = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                revision.append(Character.forDigit((digest[i] & 0xff) >> 4, 16));
                revision.append(Character.forDigit(digest[i] & 15, 16));
            }
            return revision.toString();
        } catch (NoSuchAlgorithmException unsupported) {
            throw new AssertionError(unsupported);
        }
    }

    private static WebResourceResponse transparent() {
        return response("image/svg+xml", new ByteArrayInputStream(TRANSPARENT));
    }

    private static WebResourceResponse response(String mime, InputStream input) {
        return new WebResourceResponse(mime, null, 200, "OK", Map.of("Cache-Control", "no-store"), input);
    }
}
