package com.ronremote.accessibility;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import com.ronremote.remote_input.CoordinateTransformer;
import com.ronremote.remote_input.RemoteInputEvent;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Android AccessibilityService executing user-permitted remote gestures and navigation commands.
 * Security Guard: Ignores all input unless an authenticated, user-approved SessionManager session is active.
 * API Compatibility:
 * - API 24+ (Android 7.0+): Full GestureDescription.Builder support (tap, double tap, long press, swipe, scroll, drag).
 * - API 23 (Android 6.0): Global navigation (Back/Home/Recents), node-based click/scroll fallback, and text injection.
 */
public class RonRemoteAccessibilityService extends AccessibilityService {

    private static volatile RonRemoteAccessibilityService activeInstance;
    private static final AtomicBoolean sessionAuthorized = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long lastProcessedSeq = -1;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        activeInstance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Observed passively for focus state; no background scraping or logging.
    }

    @Override
    public void onInterrupt() {
        sessionAuthorized.set(false);
    }

    @Override
    public void onDestroy() {
        sessionAuthorized.set(false);
        activeInstance = null;
        super.onDestroy();
    }

    public static RonRemoteAccessibilityService getInstance() {
        return activeInstance;
    }

    public static void setSessionAuthorized(boolean authorized) {
        sessionAuthorized.set(authorized);
    }

    public void executeRemoteEvent(RemoteInputEvent event) {
        if (!sessionAuthorized.get() || event == null || event.type == null) {
            return;
        }
        if (event.sequenceId > 0 && event.sequenceId <= lastProcessedSeq) {
            return;
        }
        lastProcessedSeq = event.sequenceId;

        mainHandler.post(() -> {
            switch (event.type) {
                case BACK:
                    performGlobalAction(GLOBAL_ACTION_BACK);
                    break;
                case HOME:
                    performGlobalAction(GLOBAL_ACTION_HOME);
                    break;
                case RECENTS:
                    performGlobalAction(GLOBAL_ACTION_RECENTS);
                    break;
                case TEXT_INPUT:
                    injectTextIntoFocusedField(event.textPayload);
                    break;
                case TAP:
                case DOUBLE_TAP:
                case LONG_PRESS:
                case SWIPE:
                case SCROLL:
                case DRAG:
                    dispatchTouchGesture(event);
                    break;
                default:
                    break;
            }
        });
    }

    private void dispatchTouchGesture(RemoteInputEvent event) {
        DisplayMetrics metrics = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (wm != null) {
            wm.getDefaultDisplay().getRealMetrics(metrics);
        } else {
            metrics = getResources().getDisplayMetrics();
        }

        PointF start = CoordinateTransformer.normalizedToTargetPixels(
                event.startX, event.startY, metrics.widthPixels, metrics.heightPixels, 0
        );
        PointF end = CoordinateTransformer.normalizedToTargetPixels(
                event.endX, event.endY, metrics.widthPixels, metrics.heightPixels, 0
        );

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (event.type == RemoteInputEvent.ActionType.DOUBLE_TAP) {
                dispatchSingleTapApi24(start.x, start.y, 45);
                mainHandler.postDelayed(() -> dispatchSingleTapApi24(start.x, start.y, 45), 110);
                return;
            }
            Path path = new Path();
            path.moveTo(start.x, start.y);
            long duration = Math.max(40L, event.durationMs);
            if (event.type == RemoteInputEvent.ActionType.SWIPE
                    || event.type == RemoteInputEvent.ActionType.SCROLL
                    || event.type == RemoteInputEvent.ActionType.DRAG) {
                path.lineTo(end.x, end.y);
            } else if (event.type == RemoteInputEvent.ActionType.LONG_PRESS) {
                duration = Math.max(600L, event.durationMs);
            }
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, duration);
            GestureDescription description = new GestureDescription.Builder()
                    .addStroke(stroke)
                    .build();
            dispatchGesture(description, null, null);
        } else {
            // Android 6.0 (API 23) graceful node-tree fallback (arbitrary coordinates unavailable prior to API 24)
            performApi23NodeFallback(event, Math.round(start.x), Math.round(start.y));
        }
    }

    private void dispatchSingleTapApi24(float x, float y, long durationMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription desc = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, durationMs))
                .build();
        dispatchGesture(desc, null, null);
    }

    private void performApi23NodeFallback(RemoteInputEvent event, int px, int py) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        AccessibilityNodeInfo target = findSmallestClickableNodeAt(root, px, py);
        if (target != null) {
            if (event.type == RemoteInputEvent.ActionType.LONG_PRESS) {
                target.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK);
            } else if (event.type == RemoteInputEvent.ActionType.SCROLL) {
                int action = (event.endY < event.startY)
                        ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
                target.performAction(action);
            } else {
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        }
        root.recycle();
    }

    private AccessibilityNodeInfo findSmallestClickableNodeAt(AccessibilityNodeInfo node, int x, int y) {
        if (node == null) return null;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        if (!bounds.contains(x, y)) return null;

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            AccessibilityNodeInfo hit = findSmallestClickableNodeAt(child, x, y);
            if (hit != null) {
                return hit;
            }
        }
        return (node.isClickable() || node.isScrollable()) ? node : null;
    }

    private void injectTextIntoFocusedField(String text) {
        if (text == null) return;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;
        AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focused != null && focused.isEditable()) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
            focused.recycle();
        }
        root.recycle();
    }
}
