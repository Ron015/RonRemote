package com.ronremote.remote_input;

import android.graphics.PointF;

/**
 * Handles bi-directional coordinate normalization, aspect-ratio letterboxing compensation,
 * display density scaling, and 0/90/180/270-degree rotation transforms between heterogeneous
 * Android screens.
 */
public final class CoordinateTransformer {

    private CoordinateTransformer() {}

    /**
     * Converts a touch position on the Controller's SurfaceView into normalized [0..1]
     * coordinates relative to the rendered remote video viewport (accounting for letterbox bars).
     */
    public static PointF viewToNormalized(
            float touchX,
            float touchY,
            int viewWidth,
            int viewHeight,
            int videoWidth,
            int videoHeight
    ) {
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) {
            return new PointF(0f, 0f);
        }
        float viewAspect = (float) viewWidth / viewHeight;
        float videoAspect = (float) videoWidth / videoHeight;

        float renderW;
        float renderH;
        float offsetX;
        float offsetY;

        if (viewAspect > videoAspect) {
            renderH = viewHeight;
            renderW = renderH * videoAspect;
            offsetX = (viewWidth - renderW) / 2f;
            offsetY = 0f;
        } else {
            renderW = viewWidth;
            renderH = renderW / videoAspect;
            offsetX = 0f;
            offsetY = (viewHeight - renderH) / 2f;
        }

        float nx = clamp01((touchX - offsetX) / renderW);
        float ny = clamp01((touchY - offsetY) / renderH);
        return new PointF(nx, ny);
    }

    /**
     * Converts normalized [0..1] coordinates received on the Host into physical screen pixels,
     * honoring current display rotation and density bounds.
     */
    public static PointF normalizedToTargetPixels(
            float nx,
            float ny,
            int targetScreenWidth,
            int targetScreenHeight,
            int rotationDegrees
    ) {
        float rx = clamp01(nx);
        float ry = clamp01(ny);
        float tx;
        float ty;

        switch (rotationDegrees) {
            case 90:
                tx = ry;
                ty = 1f - rx;
                break;
            case 180:
                tx = 1f - rx;
                ty = 1f - ry;
                break;
            case 270:
                tx = 1f - ry;
                ty = rx;
                break;
            default:
                tx = rx;
                ty = ry;
                break;
        }

        float px = tx * Math.max(1, targetScreenWidth - 1);
        float py = ty * Math.max(1, targetScreenHeight - 1);
        return new PointF(px, py);
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }
}
