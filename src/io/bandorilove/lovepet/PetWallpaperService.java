package io.bandorilove.lovepet;

import android.app.KeyguardManager;
import android.app.Presentation;
import android.app.WallpaperManager;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.wallpaper.WallpaperService;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Display;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;

import java.util.HashSet;
import java.util.Set;

public final class PetWallpaperService extends WallpaperService {
    static final String GAZE_SETTING = "wallpaper-gaze";
    private static final long RENDERER_RETRY_DELAY_MS = 500;
    private static final long RENDERER_RETRY_INTERVAL_MS = 30_000;
    private static final long SURFACE_GRACE_MS = 5_000;
    private static final long VISIBILITY_GRACE_MS = 450;
    private static final long TAP_MAX_DURATION_MS = 300;
    private static final Set<PetEngine> engines = new HashSet<>();

    static void refreshAppliedWallpaper() {
        for (PetEngine engine : engines) {
            if (!engine.isPreview() && engine.player != null) engine.refreshWallpaper();
        }
    }

    static void updatePetStatus() {
        for (PetEngine engine : engines) if (engine.player != null) engine.player.status();
    }

    private static void updatePlaybackOwner() {
        PetEngine owner = null;
        for (PetEngine engine : engines) {
            if (engine.player == null || !engine.visible || engine.surfaceWidth <= 0) continue;
            if (owner == null || (engine.isPreview() && !owner.isPreview())) owner = engine;
        }
        for (PetEngine engine : engines) {
            if (engine.player != null) engine.player.setPlaybackActive(engine == owner);
        }
    }

    @Override public Engine onCreateEngine() { return new PetEngine(); }

    @Override public void onCreate() {
        super.onCreate();
        DesktopRuntime.initialize(this);
    }

    private final class PetEngine extends Engine {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final Runnable retryRenderer = this::startRenderer;
        private final Runnable releaseDetachedRenderer = this::release;
        private final Runnable pauseHiddenRenderer = () -> setRendererVisible(false);
        private final Runnable updateGazeFrame = this::updateGaze;
        private final int tapSlop = ViewConfiguration.get(PetWallpaperService.this).getScaledTouchSlop();
        private VirtualDisplay display;
        private Presentation presentation;
        private PetWeb player;
        private View recoveryCover;
        private int surfaceWidth;
        private int surfaceHeight;
        private int displayWidth;
        private int displayHeight;
        private boolean visible;
        private float pageOffset;
        private boolean rendererVisible;
        private boolean destroyed;
        private boolean gazeEnabled;
        private boolean tapInterrupted;
        private int gazePointer = -1;
        private float downX, downY, gazeX, gazeY;
        private float petGazeX, petGazeY;
        private PetService gazePet;
        private long suppressTapUntil;
        private long nextRendererRetryAt;

        @Override public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            engines.add(this);
            setTouchEventsEnabled(true);
            setOffsetNotificationsEnabled(false);
        }

        @Override public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.onSurfaceChanged(holder, format, width, height);
            if (width <= 0 || height <= 0) return;
            surfaceWidth = width;
            surfaceHeight = height;
            main.removeCallbacks(releaseDetachedRenderer);
            if (display != null) {
                if (width != displayWidth || height != displayHeight) {
                    display.resize(width, height, getResources().getDisplayMetrics().densityDpi);
                    displayWidth = width;
                    displayHeight = height;
                }
                if (display.getSurface() != holder.getSurface()) display.setSurface(holder.getSurface());
                setRendererVisible(visible);
                if (player != null) player.setWallpaperTiltVisible(visible);
                updatePlaybackOwner();
                return;
            }
            startRenderer();
        }

        private void startRenderer() {
            main.removeCallbacks(retryRenderer);
            SurfaceHolder holder = getSurfaceHolder();
            if (destroyed || display != null || surfaceWidth <= 0 || !holder.getSurface().isValid()) return;
            createRenderer();
        }

        private void createRenderer() {
            try {
                display = getSystemService(DisplayManager.class).createVirtualDisplay(
                        "LuvPet wallpaper", surfaceWidth, surfaceHeight, getResources().getDisplayMetrics().densityDpi,
                        getSurfaceHolder().getSurface(), DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                                | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
                if (display == null) throw new IllegalStateException("Wallpaper display unavailable");
                displayWidth = surfaceWidth;
                displayHeight = surfaceHeight;
                presentation = new Presentation(PetWallpaperService.this, display.getDisplay());
                presentation.setCancelable(false);
                Window window = presentation.getWindow();
                window.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
                window.setBackgroundDrawableResource(android.R.color.transparent);
                window.setDecorFitsSystemWindows(false);
                FrameLayout content = new FrameLayout(presentation.getContext());
                if (!isPreview()) {
                    recoveryCover = LayoutInflater.from(presentation.getContext())
                            .inflate(R.layout.wallpaper_recovery_cover, content, false);
                    content.addView(recoveryCover);
                }
                Presentation current = presentation;
                presentation.setContentView(content);
                presentation.show();
                if (window.getInsetsController() != null) window.getInsetsController().hide(WindowInsets.Type.systemBars());
                if (isPreview()) attachRenderer(current, content);
                else {
                    // Submit the cover before starting WebView and loading the Live2D scene.
                    Runnable attach = () -> attachRenderer(current, content);
                    content.getViewTreeObserver().registerFrameCommitCallback(() -> main.post(attach));
                    content.postDelayed(attach, 150);
                }
            } catch (RuntimeException error) {
                Log.e("BandoriLovePet", "Wallpaper renderer failed", error);
                recordStartupFailure();
                rendererFailed();
            }
        }

        private void attachRenderer(Presentation current, FrameLayout content) {
            if (presentation != current || player != null) return;
            try {
                player = new PetWeb(current.getContext(), false, () -> {}, () -> {}, () -> {},
                        ignored -> {}, ignored -> {}, ignored -> {}, this::rendererFailed);
                PetWeb renderer = player;
                renderer.onWallpaperFrameReady(() -> showLiveFrame(renderer));
                content.addView(renderer.view(), 0, new FrameLayout.LayoutParams(-1, -1));
                renderer.loadWallpaper(isPreview());
                renderer.setWallpaperOffset(pageOffset);
                gazeEnabled = renderer.wallpaperGazeEnabled();
                rendererVisible = visible && surfaceWidth > 0;
                renderer.wallpaperVisible(rendererVisible);
                renderer.setWallpaperTiltVisible(rendererVisible);
                updatePlaybackOwner();
            } catch (RuntimeException error) {
                Log.e("BandoriLovePet", "Wallpaper WebView startup failed", error);
                recordStartupFailure();
                rendererFailed();
            }
        }

        @Override public void onVisibilityChanged(boolean visible) {
            if (visible && !this.visible && isPreview()) DesktopRuntime.signal("wallpaper-preview-visible");
            this.visible = visible;
            main.removeCallbacks(pauseHiddenRenderer);
            if (!visible) {
                endGaze(true);
                if (player != null) player.setWallpaperTiltVisible(false);
                main.postDelayed(pauseHiddenRenderer, VISIBILITY_GRACE_MS);
                main.removeCallbacks(retryRenderer);
                nextRendererRetryAt = 0;
            } else if (player == null) {
                startRenderer();
            } else {
                if (!isPreview()) refreshWallpaper();
                setRendererVisible(surfaceWidth > 0);
                player.setWallpaperTiltVisible(surfaceWidth > 0);
            }
            updatePlaybackOwner();
        }

        private void setRendererVisible(boolean showing) {
            if (player == null || rendererVisible == showing) return;
            rendererVisible = showing;
            player.wallpaperVisible(showing);
        }

        private void showLiveFrame(PetWeb current) {
            if (player != current) return;
            View cover = recoveryCover;
            recoveryCover = null;
            if (cover != null) {
                cover.animate().alpha(0f).setDuration(180).setInterpolator(new DecelerateInterpolator()).withEndAction(() -> {
                    if (cover.getParent() instanceof ViewGroup) ((ViewGroup) cover.getParent()).removeView(cover);
                }).start();
            }
        }

        private void recordStartupFailure() {
            RuntimeDiagnostics.event(PetWallpaperService.this, isPreview() ? RuntimeDiagnostics.Area.WALLPAPER_PREVIEW
                    : RuntimeDiagnostics.Area.WALLPAPER_RENDER, "壁纸渲染器启动失败");
        }

        private void rendererFailed() {
            release();
            long now = SystemClock.uptimeMillis();
            if (visible && now >= nextRendererRetryAt) {
                nextRendererRetryAt = now + RENDERER_RETRY_INTERVAL_MS;
                main.postDelayed(retryRenderer, RENDERER_RETRY_DELAY_MS);
            }
        }

        @Override public void onOffsetsChanged(float x, float y, float xStep, float yStep, int xPixels, int yPixels) {
            float next = xStep > 0 && Float.isFinite(x) ? Math.max(-1, Math.min(1, x * 2 - 1)) : 0;
            if (Math.abs(next - pageOffset) < .003f) return;
            pageOffset = next;
            if (player != null) player.setWallpaperOffset(pageOffset);
        }

        @Override public void onTouchEvent(MotionEvent event) {
            if (player == null || !visible || surfaceWidth <= 0) return;
            if (isPreview()) {
                MotionEvent touch = MotionEvent.obtain(event);
                player.view().dispatchTouchEvent(touch);
                touch.recycle();
                return;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    endGaze(true);
                    suppressTapUntil = 0;
                    tapInterrupted = false;
                    gazePointer = event.getPointerId(0);
                    downX = gazeX = event.getX();
                    downY = gazeY = event.getY();
                    player.wallpaperPointer("down", downX, downY, gazeEnabled);
                    petGazeX = event.getRawX();
                    petGazeY = event.getRawY();
                    if (getDisplayContext().getDisplay().getDisplayId() == Display.DEFAULT_DISPLAY
                            && !getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                        gazePet = PetService.startHomeTouchGaze(petGazeX, petGazeY);
                    }
                    break;
                case MotionEvent.ACTION_MOVE:
                    int index = event.findPointerIndex(gazePointer);
                    if (index < 0) return;
                    gazeX = event.getX(index);
                    gazeY = event.getY(index);
                    petGazeX = event.getRawX(index);
                    petGazeY = event.getRawY(index);
                    float dx = gazeX - downX, dy = gazeY - downY;
                    tapInterrupted |= dx * dx + dy * dy > tapSlop * tapSlop;
                    if (!main.hasCallbacks(updateGazeFrame)) main.postDelayed(updateGazeFrame, 16);
                    break;
                case MotionEvent.ACTION_UP:
                    if (tapInterrupted || (gazePointer >= 0
                            && event.getEventTime() - event.getDownTime() >= TAP_MAX_DURATION_MS)) suppressNextTap();
                    if (gazePointer >= 0) player.wallpaperPointer("up", event.getX(), event.getY());
                    if (gazePet != null) {
                        gazePet.endHomeTouchGaze(true);
                        gazePet = null;
                    }
                    endGaze(false);
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    tapInterrupted = true;
                    endGaze(true);
                    break;
                case MotionEvent.ACTION_CANCEL:
                    endGaze(true);
                    break;
                default:
                    break;
            }
        }

        private void updateGaze() {
            if (gazePointer >= 0 && player != null) player.wallpaperPointer("move", gazeX, gazeY, gazeEnabled);
            if (gazePet != null) gazePet.updateHomeTouchGaze(petGazeX, petGazeY);
        }

        private void refreshWallpaper() {
            player.refreshAppliedWallpaper();
            boolean enabled = player.wallpaperGazeEnabled();
            if (enabled == gazeEnabled) return;
            gazeEnabled = enabled;
            if (!enabled) {
                if (gazePointer >= 0 && player != null) player.resetTouchGaze();
            }
        }

        private void endGaze(boolean suppressTap) {
            main.removeCallbacks(updateGazeFrame);
            if (gazePet != null) {
                gazePet.endHomeTouchGaze(false);
                gazePet = null;
            }
            if (gazePointer < 0) return;
            gazePointer = -1;
            if (suppressTap) {
                suppressNextTap();
                if (player != null) player.wallpaperPointer("cancel", 0, 0);
            }
            if (gazeEnabled && player != null) player.resetTouchGaze();
        }

        private void suppressNextTap() { suppressTapUntil = SystemClock.uptimeMillis() + 240; }

        @Override public Bundle onCommand(String action, int x, int y, int z, Bundle extras, boolean resultRequested) {
            if (WallpaperManager.COMMAND_TAP.equals(action) && player != null && !isPreview()) {
                PetWeb current = player;
                // The launcher command and the mirrored touch arrive on separate channels.
                main.postDelayed(() -> {
                    if (player == current && visible && surfaceWidth > 0 && gazePointer < 0
                            && SystemClock.uptimeMillis() >= suppressTapUntil) current.wallpaperTap(x, y);
                }, 55);
            }
            return null;
        }

        @Override public void onSurfaceDestroyed(SurfaceHolder holder) {
            clearSurfaceState();
            if (display != null) {
                setRendererVisible(false);
                if (player != null) player.setWallpaperTiltVisible(false);
                display.setSurface(null);
                main.postDelayed(releaseDetachedRenderer, SURFACE_GRACE_MS);
            }
            super.onSurfaceDestroyed(holder);
        }

        private void clearSurfaceState() {
            endGaze(true);
            main.removeCallbacks(retryRenderer);
            main.removeCallbacks(releaseDetachedRenderer);
            main.removeCallbacks(pauseHiddenRenderer);
            surfaceWidth = 0;
            surfaceHeight = 0;
            nextRendererRetryAt = 0;
            updatePlaybackOwner();
        }

        private void release() {
            endGaze(true);
            main.removeCallbacks(pauseHiddenRenderer);
            rendererVisible = false;
            recoveryCover = null;
            if (player != null) {
                if (player.view().getParent() instanceof ViewGroup) {
                    ((ViewGroup) player.view().getParent()).removeView(player.view());
                }
                player.destroy();
                player = null;
            }
            if (presentation != null) {
                presentation.dismiss();
                presentation = null;
            }
            if (display != null) {
                display.release();
                display = null;
            }
            updatePlaybackOwner();
        }

        @Override public void onDestroy() {
            destroyed = true;
            engines.remove(this);
            clearSurfaceState();
            release();
            super.onDestroy();
        }
    }
}
