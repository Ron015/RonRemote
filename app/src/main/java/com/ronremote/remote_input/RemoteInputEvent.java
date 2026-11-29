package com.ronremote.remote_input;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/**
 * Strongly typed remote input command payload serialized over the encrypted WebRTC DataChannel.
 */
public class RemoteInputEvent {

    public enum ActionType {
        TAP,
        DOUBLE_TAP,
        LONG_PRESS,
        SWIPE,
        SCROLL,
        DRAG,
        BACK,
        HOME,
        RECENTS,
        TEXT_INPUT,
        CLIPBOARD_OFFER
    }

    public ActionType type;
    public float startX; // Normalized [0.0 .. 1.0]
    public float startY; // Normalized [0.0 .. 1.0]
    public float endX;
    public float endY;
    public long durationMs;
    public String textPayload;
    public long sequenceId;

    public static RemoteInputEvent tap(float nx, float ny, long seq) {
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = ActionType.TAP;
        e.startX = nx;
        e.startY = ny;
        e.durationMs = 60;
        e.sequenceId = seq;
        return e;
    }

    public static RemoteInputEvent doubleTap(float nx, float ny, long seq) {
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = ActionType.DOUBLE_TAP;
        e.startX = nx;
        e.startY = ny;
        e.durationMs = 50;
        e.sequenceId = seq;
        return e;
    }

    public static RemoteInputEvent longPress(float nx, float ny, long seq) {
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = ActionType.LONG_PRESS;
        e.startX = nx;
        e.startY = ny;
        e.durationMs = 650;
        e.sequenceId = seq;
        return e;
    }

    public static RemoteInputEvent gesture(ActionType type, float sx, float sy, float ex, float ey, long durMs, long seq) {
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = type;
        e.startX = sx;
        e.startY = sy;
        e.endX = ex;
        e.endY = ey;
        e.durationMs = Math.max(80, durMs);
        e.sequenceId = seq;
        return e;
    }

    public static RemoteInputEvent globalNav(ActionType navType, long seq) {
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = navType;
        e.sequenceId = seq;
        return e;
    }

    public static RemoteInputEvent textInput(String text, long seq) {
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = ActionType.TEXT_INPUT;
        e.textPayload = text;
        e.sequenceId = seq;
        return e;
    }

    public static RemoteInputEvent clipboardOffer(String text, long seq) {
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = ActionType.CLIPBOARD_OFFER;
        e.textPayload = text;
        e.sequenceId = seq;
        return e;
    }

    public byte[] toBytes() throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("t", type.name());
        obj.put("sx", startX);
        obj.put("sy", startY);
        obj.put("ex", endX);
        obj.put("ey", endY);
        obj.put("d", durationMs);
        obj.put("seq", sequenceId);
        if (textPayload != null) {
            obj.put("txt", textPayload);
        }
        return obj.toString().getBytes(StandardCharsets.UTF_8);
    }

    public static RemoteInputEvent fromBytes(byte[] bytes) throws Exception {
        JSONObject obj = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        RemoteInputEvent e = new RemoteInputEvent();
        e.type = ActionType.valueOf(obj.getString("t"));
        e.startX = (float) obj.optDouble("sx", 0.0);
        e.startY = (float) obj.optDouble("sy", 0.0);
        e.endX = (float) obj.optDouble("ex", 0.0);
        e.endY = (float) obj.optDouble("ey", 0.0);
        e.durationMs = obj.optLong("d", 100);
        e.sequenceId = obj.optLong("seq", 0);
        e.textPayload = obj.optString("txt", null);
        return e;
    }
}
