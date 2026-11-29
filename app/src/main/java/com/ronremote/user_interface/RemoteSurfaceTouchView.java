package com.ronremote.user_interface;

import android.content.Context;
import android.graphics.PointF;
import android.util.AttributeSet;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.SurfaceView;

import com.ronremote.remote_input.CoordinateTransformer;
import com.ronremote.remote_input.RemoteInputEvent;

/**
 * Custom native SurfaceView that hosts decoded H.264 video frames while translating
 * taps, double taps, long presses, drags, swipes, and scrolls into normalized remote events.
 */
public class RemoteSurfaceTouchView extends SurfaceView {

    public interface RemoteGestureListener {
        void onRemoteGesture(RemoteInputEvent event);
    }

    private GestureDetector gestureDetector;
    private RemoteGestureListener gestureListener;
    private int remoteVideoWidth = 720;
    private int remoteVideoHeight = 1280;
    private boolean dragModeEnabled = false;
    private float dragStartX;
    private float dragStartY;
    private long dragStartTime;

    public RemoteSurfaceTouchView(Context context) {
        super(context);
        init(context);
    }

    public RemoteSurfaceTouchView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init(context);
    }

    private void init(Context context) {
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                PointF n = toNormalized(e.getX(), e.getY());
                emit(RemoteInputEvent.tap(n.x, n.y, 0));
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                PointF n = toNormalized(e.getX(), e.getY());
                emit(RemoteInputEvent.doubleTap(n.x, n.y, 0));
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                PointF n = toNormalized(e.getX(), e.getY());
                emit(RemoteInputEvent.longPress(n.x, n.y, 0));
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) return false;
                PointF s = toNormalized(e1.getX(), e1.getY());
                PointF d = toNormalized(e2.getX(), e2.getY());
                emit(RemoteInputEvent.gesture(RemoteInputEvent.ActionType.SWIPE, s.x, s.y, d.x, d.y, 240, 0));
                return true;
            }
        });
    }

    public void setRemoteVideoDimensions(int width, int height) {
        if (width > 0 && height > 0) {
            this.remoteVideoWidth = width;
            this.remoteVideoHeight = height;
        }
    }

    public void setDragModeEnabled(boolean enabled) {
        this.dragModeEnabled = enabled;
    }

    public void setRemoteGestureListener(RemoteGestureListener listener) {
        this.gestureListener = listener;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (dragModeEnabled) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                dragStartX = event.getX();
                dragStartY = event.getY();
                dragStartTime = System.currentTimeMillis();
                return true;
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                PointF s = toNormalized(dragStartX, dragStartY);
                PointF d = toNormalized(event.getX(), event.getY());
                long dur = Math.max(200L, System.currentTimeMillis() - dragStartTime);
                emit(RemoteInputEvent.gesture(RemoteInputEvent.ActionType.DRAG, s.x, s.y, d.x, d.y, dur, 0));
                return true;
            }
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event);
    }

    private PointF toNormalized(float x, float y) {
        return CoordinateTransformer.viewToNormalized(
                x, y, getWidth(), getHeight(), remoteVideoWidth, remoteVideoHeight
        );
    }

    private void emit(RemoteInputEvent event) {
        if (gestureListener != null) {
            gestureListener.onRemoteGesture(event);
        }
    }
}
