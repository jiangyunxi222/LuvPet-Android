package io.bandorilove.lovepet;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

final class WorkshopDownload {
    private static final String PREFERENCES = "workshop-download";

    static final class Job {
        final long id;
        final String name;
        final String title;
        final String token;

        Job(long id, String name, String title, String token) {
            this.id = id;
            this.name = name;
            this.title = title;
            this.token = token;
        }
    }

    static final class Status {
        final int state;
        final int percent;

        Status(int state, int percent) {
            this.state = state;
            this.percent = percent;
        }
    }

    private WorkshopDownload() {}

    static Job enqueue(Context context, WorkshopCatalog.Model model) throws IOException {
        return enqueueFile(context, model.file, model.filename, model.title);
    }

    private static synchronized Job enqueueFile(Context context, Uri file, String name, String title) throws IOException {
        Job pending = pending(context);
        if (pending != null) return pending;
        String token = UUID.randomUUID().toString();
        DownloadManager.Request request = new DownloadManager.Request(file)
                .setTitle(title)
                .setDescription(context.getString(R.string.workshop_title))
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, token + "-" + name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE);
        DownloadManager manager = context.getSystemService(DownloadManager.class);
        long id = manager.enqueue(request);
        if (!preferences(context).edit().putLong("id", id).putString("name", name)
                .putString("title", title).putString("token", token).commit()) {
            manager.remove(id);
            throw new IOException("无法记录模型下载");
        }
        return new Job(id, name, title, token);
    }

    static synchronized Job pending(Context context) {
        SharedPreferences prefs = preferences(context);
        long id = prefs.getLong("id", -1);
        if (id < 0) return null;
        String name = prefs.getString("name", "");
        return new Job(id, name, prefs.getString("title", name), prefs.getString("token", ""));
    }

    static Status status(Context context, Job job) {
        DownloadManager manager = context.getSystemService(DownloadManager.class);
        try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(job.id))) {
            if (cursor != null && cursor.moveToFirst()) {
                int state = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                long total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                long bytes = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                if (total <= ModelStore.MAX_BYTES && bytes <= ModelStore.MAX_BYTES) {
                    return new Status(state, total > 0 ? (int) Math.min(100, Math.max(0, bytes) * 100 / total) : -1);
                }
            }
        } catch (RuntimeException unavailable) {
            return new Status(DownloadManager.STATUS_PAUSED, -1);
        }
        return new Status(DownloadManager.STATUS_FAILED, -1);
    }

    static InputStream open(Context context, Job job) throws IOException {
        ParcelFileDescriptor file = context.getSystemService(DownloadManager.class).openDownloadedFile(job.id);
        return new ParcelFileDescriptor.AutoCloseInputStream(file);
    }

    static synchronized void discard(Context context, Job job) {
        Job pending = pending(context);
        if (pending == null || !pending.token.equals(job.token)) return;
        if (!preferences(context).edit().clear().commit()) return;
        try {
            context.getSystemService(DownloadManager.class).remove(job.id);
        } catch (RuntimeException unavailable) {
            Log.w("LuvPet", "Could not remove temporary workshop download", unavailable);
        }
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

}
