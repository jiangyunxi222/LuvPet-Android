package io.bandorilove.lovepet;

import android.app.WallpaperManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.util.function.Consumer;

final class WallpaperOperations {
    private WallpaperOperations() {}

    static Intent preview(ComponentName component) {
        return new Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component);
    }

    static Intent chooser() {
        return new Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER);
    }

    static void rememberBeforeApply(Context context, WallpaperRecovery recovery, WallpaperManager manager) {
        int screen = WallpaperManager.FLAG_SYSTEM;
        ComponentName previous = WallpaperRecovery.activeComponent(context, screen);
        if (!new ComponentName(context, PetWallpaperService.class).equals(previous)) {
            recovery.rememberPrevious(manager.getWallpaperId(screen), previous);
        }
    }

    static boolean applicationConfirmed(Context context, boolean active, int initialId, boolean confirmed) {
        return active && (confirmed || initialId < 0
                || WallpaperManager.getInstance(context).getWallpaperId(WallpaperManager.FLAG_SYSTEM) != initialId);
    }

    static boolean finishPrepared(Context context, String request, boolean applied,
            Consumer<WallpaperSnapshot> release) {
        WallpaperSnapshot obsolete;
        synchronized (WallpaperSnapshot.class) {
            WallpaperSnapshot pending = WallpaperSnapshot.pending(context);
            if (pending == null || !pending.request().equals(request)) return false;
            obsolete = applied ? WallpaperSnapshot.applied(context) : pending;
            if (applied && !pending.apply(context)) return false;
            WallpaperSnapshot.clearPending(context);
        }
        if (applied) DesktopRuntime.signal(WallpaperSnapshot.APPLIED_KEY);
        if (obsolete != null) release.accept(obsolete);
        return true;
    }

    static boolean restorePhotoIfCurrent(Context context, WallpaperRecovery recovery, int expectedId, Uri selected)
            throws IOException {
        WallpaperManager manager = WallpaperManager.getInstance(context);
        if (!isCurrent(context, manager, expectedId)) return false;
        if (!manager.isSetWallpaperAllowed()) throw new SecurityException("Wallpaper setting restricted");
        if (selected != null) recovery.rememberPhoto(expectedId, selected);
        if (!isCurrent(context, manager, expectedId)) return false;
        recovery.restorePhoto();
        return true;
    }

    private static boolean isCurrent(Context context, WallpaperManager manager, int id) {
        int screen = WallpaperManager.FLAG_SYSTEM;
        return manager.getWallpaperId(screen) == id && WallpaperRecovery.isApplied(context, screen);
    }

    static WallpaperSnapshot finishExit(Context context, WallpaperRecovery recovery, boolean quiet) {
        WallpaperSnapshot previous = WallpaperSnapshot.clearInactiveApplied(context);
        if (quiet) {
            recovery.cancelExit();
            recovery.acknowledgeExit();
        } else {
            recovery.confirmExit();
        }
        return previous;
    }

    static void releaseResources(Context context, ModelStore store, WallpaperSnapshot previous) {
        synchronized (store) {
            store.releaseUnusedWallpaperModel(previous.model());
            for (String id : previous.media()) {
                if (WallpaperSnapshot.keepsMedia(context, id)) continue;
                File media = WallpaperMedia.find(context, id);
                if (media != null) media.delete();
            }
        }
    }
}
