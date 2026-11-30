package com.ronremote.screen_capture;

import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;
import android.view.WindowMetrics;

/**
 * Pure-Java Android MediaProjection API controller compatible with Android 6.0 (API 23)
 * through Android 15 (API 35).
 *
 * Key Android 14/15 (API 34+) compliance handled automatically:
 * - Uses {@link MediaProjectionConfig#createConfigForDefaultDisplay()} for full-screen consent.
 * - Registers {@link MediaProjection.Callback} strictly before calling {@code createVirtualDisplay}.
 * - Reuses the active {@link VirtualDisplay} via {@code resize()} and {@code setSurface()} on
 *   orientation or quality changes rather than calling {@code createVirtualDisplay()} again.
 * - Handles {@code onCapturedContentResize} and {@code onCapturedContentVisibilityChanged}.
 */
public class MediaProjectionController {

    private static final String VIRTUAL_DISPLAY_NAME = "RonRemote-VirtualDisplay";

    public interface ProjectionListener {
        void onProjectionStopped();
        void onCapturedContentResized(int width, int height);
        void onCapturedContentVisibilityChanged(boolean isVisible);
    }

    public static final class DisplaySize {
        public final int widthPx;
        public final int heightPx;
        public final int densityDpi;

        public DisplaySize(int widthPx, int heightPx, int densityDpi) {
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            this.densityDpi = densityDpi;
        }
    }

    private final Context appContext;
    private final Handler callbackHandler;

    private MediaProjection mediaProjection;
    private MediaProjection.Callback projectionCallback;
    private VirtualDisplay virtualDisplay;
    private ProjectionListener listener;

    private int activeWidth = 0;
    private int activeHeight = 0;
    private int activeDensityDpi = 0;
    private volatile boolean active = false;

    public MediaProjectionController(Context context) {
        this.appContext = context.getApplicationContext();
        this.callbackHandler = new Handler(Looper.getMainLooper());
    }

    /**
     * Builds the system screen-capture consent intent. On Android 14+ (API 34+), requests
     * default display capture via {@link MediaProjectionConfig#createConfigForDefaultDisplay()}.
     */
    public static Intent createScreenCaptureIntent(Context context) {
        MediaProjectionManager mpm =
                (MediaProjectionManager) context.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
        }
        return mpm.createScreenCaptureIntent();
    }

    /**
     * Queries the real physical display dimensions and DPI safely across API 23 through API 35.
     */
    public static DisplaySize getRealDisplaySize(Context context) {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int densityDpi = metrics.densityDpi;
        WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowMetrics windowMetrics = wm.getCurrentWindowMetrics();
                Rect bounds = windowMetrics.getBounds();
                return new DisplaySize(bounds.width(), bounds.height(), densityDpi);
            } else {
                DisplayMetrics realMetrics = new DisplayMetrics();
                wm.getDefaultDisplay().getRealMetrics(realMetrics);
                return new DisplaySize(realMetrics.widthPixels, realMetrics.heightPixels, realMetrics.densityDpi);
            }
        }
        return new DisplaySize(metrics.widthPixels, metrics.heightPixels, densityDpi);
    }

    /**
     * Acquires a {@link MediaProjection} from the user consent result and registers the mandatory
     * {@link MediaProjection.Callback}. Must be called AFTER {@code Service.startForeground(...)}
     * with {@code FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION}.
     */
    public synchronized boolean startProjection(
            int resultCode,
            Intent resultData,
            ProjectionListener listener
    ) {
        stopProjection();
        this.listener = listener;

        MediaProjectionManager mpm =
                (MediaProjectionManager) appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        if (mpm == null || resultData == null) {
            return false;
        }

        mediaProjection = mpm.getMediaProjection(resultCode, resultData);
        if (mediaProjection == null) {
            return false;
        }

        projectionCallback = new MediaProjection.Callback() {
            @Override
            public void onStop() {
                ProjectionListener cb = MediaProjectionController.this.listener;
                releaseVirtualDisplayOnly();
                active = false;
                mediaProjection = null;
                if (cb != null) {
                    cb.onProjectionStopped();
                }
            }

            @Override
            public void onCapturedContentResize(int width, int height) {
                ProjectionListener cb = MediaProjectionController.this.listener;
                if (cb != null && width > 0 && height > 0) {
                    cb.onCapturedContentResized(width, height);
                }
            }

            @Override
            public void onCapturedContentVisibilityChanged(boolean isVisible) {
                ProjectionListener cb = MediaProjectionController.this.listener;
                if (cb != null) {
                    cb.onCapturedContentVisibilityChanged(isVisible);
                }
            }
        };

        mediaProjection.registerCallback(projectionCallback, callbackHandler);
        active = true;
        return true;
    }

    /**
     * Creates the {@link VirtualDisplay} on first call, or seamlessly resizes and swaps its
     * output {@link Surface} on subsequent calls (rotation or quality preset updates) to stay
     * fully compliant with Android 14+ single-projection rules.
     */
    public synchronized boolean attachOrUpdateSurface(Surface surface, int width, int height, int densityDpi) {
        if (mediaProjection == null || surface == null || width <= 0 || height <= 0) {
            return false;
        }
        int safeDpi = densityDpi > 0 ? densityDpi : DisplayMetrics.DENSITY_DEFAULT;

        if (virtualDisplay == null) {
            virtualDisplay = mediaProjection.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME,
                    width,
                    height,
                    safeDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    surface,
                    null,
                    callbackHandler
            );
        } else {
            // Detach old surface first, resize VirtualDisplay, then attach new encoder Surface
            virtualDisplay.setSurface(null);
            if (width != activeWidth || height != activeHeight || safeDpi != activeDensityDpi) {
                virtualDisplay.resize(width, height, safeDpi);
            }
            virtualDisplay.setSurface(surface);
        }

        activeWidth = width;
        activeHeight = height;
        activeDensityDpi = safeDpi;
        return virtualDisplay != null;
    }

    public synchronized boolean isActive() {
        return active && mediaProjection != null;
    }

    private synchronized void releaseVirtualDisplayOnly() {
        if (virtualDisplay != null) {
            try {
                virtualDisplay.setSurface(null);
                virtualDisplay.release();
            } catch (Exception ignored) {
            }
            virtualDisplay = null;
        }
        activeWidth = 0;
        activeHeight = 0;
        activeDensityDpi = 0;
    }

    public synchronized void stopProjection() {
        active = false;
        releaseVirtualDisplayOnly();
        if (mediaProjection != null) {
            try {
                if (projectionCallback != null) {
                    mediaProjection.unregisterCallback(projectionCallback);
                }
            } catch (Exception ignored) {
            }
            try {
                mediaProjection.stop();
            } catch (Exception ignored) {
            }
            mediaProjection = null;
            projectionCallback = null;
        }
        listener = null;
    }
}
