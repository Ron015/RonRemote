package com.ronremote.webrtc_signaling;

import android.content.Context;
import android.content.SharedPreferences;

import com.ronremote.firebase.FirebaseSignalingRepository;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.PeerConnection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Manages WebRTC ICE server configuration (STUN & TURN) with local persistence,
 * Firebase Realtime Database synchronization, URI validation, and ICE transport policy
 * (ALL vs. RELAY-only for strict symmetric NATs).
 */
public class IceServerConfigManager {

    private static final String PREFS_ICE = "ronremote_ice_servers";
    private static final String KEY_CUSTOM_SERVERS_JSON = "custom_ice_servers_json";
    private static final String KEY_FORCE_RELAY = "force_turn_relay";

    public static final String[] DEFAULT_STUN_URLS = new String[]{
            "stun:stun.l.google.com:19302",
            "stun:stun1.l.google.com:19302",
            "stun:stun2.l.google.com:19302",
            "stun:stun3.l.google.com:19302",
            "stun:stun.cloudflare.com:3478"
    };

    private final SharedPreferences prefs;

    public IceServerConfigManager(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_ICE, Context.MODE_PRIVATE);
    }

    /**
     * Validates a STUN/TURN URI (must begin with stun:, stuns:, turn:, or turns:).
     */
    public static boolean isValidIceUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim().toLowerCase(Locale.US);
        return (trimmed.startsWith("stun:")
                || trimmed.startsWith("stuns:")
                || trimmed.startsWith("turn:")
                || trimmed.startsWith("turns:"))
                && trimmed.length() > 6
                && !trimmed.contains(" ");
    }

    public boolean isForceRelayOnly() {
        return prefs.getBoolean(KEY_FORCE_RELAY, false);
    }

    public void setForceRelayOnly(boolean forceRelay) {
        prefs.edit().putBoolean(KEY_FORCE_RELAY, forceRelay).apply();
    }

    public PeerConnection.IceTransportsType getEffectiveIceTransportsType(
            List<FirebaseSignalingRepository.IceServerCredential> resolvedCredentials
    ) {
        if (!isForceRelayOnly()) {
            return PeerConnection.IceTransportsType.ALL;
        }
        // Only apply RELAY mode when at least one TURN/TURNS server is actually configured
        if (hasTurnServer(resolvedCredentials) || hasTurnServer(getLocalCustomServers())) {
            return PeerConnection.IceTransportsType.RELAY;
        }
        return PeerConnection.IceTransportsType.ALL;
    }

    public static boolean hasTurnServer(List<FirebaseSignalingRepository.IceServerCredential> list) {
        if (list == null) return false;
        for (FirebaseSignalingRepository.IceServerCredential cred : list) {
            if (cred != null && cred.url != null) {
                String lower = cred.url.trim().toLowerCase(Locale.US);
                if (lower.startsWith("turn:") || lower.startsWith("turns:")) {
                    return true;
                }
            }
        }
        return false;
    }

    public List<FirebaseSignalingRepository.IceServerCredential> getLocalCustomServers() {
        List<FirebaseSignalingRepository.IceServerCredential> result = new ArrayList<>();
        String raw = prefs.getString(KEY_CUSTOM_SERVERS_JSON, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) continue;
                String url = obj.optString("url", "").trim();
                if (!isValidIceUrl(url)) continue;
                result.add(new FirebaseSignalingRepository.IceServerCredential(
                        url,
                        obj.optString("username", ""),
                        obj.optString("credential", "")
                ));
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public void saveLocalCustomServers(List<FirebaseSignalingRepository.IceServerCredential> servers) {
        JSONArray arr = new JSONArray();
        if (servers != null) {
            for (FirebaseSignalingRepository.IceServerCredential cred : servers) {
                if (cred == null || !isValidIceUrl(cred.url)) continue;
                try {
                    JSONObject obj = new JSONObject();
                    obj.put("url", cred.url.trim());
                    obj.put("username", cred.username != null ? cred.username.trim() : "");
                    obj.put("credential", cred.credential != null ? cred.credential : "");
                    arr.put(obj);
                } catch (Exception ignored) {
                }
            }
        }
        prefs.edit().putString(KEY_CUSTOM_SERVERS_JSON, arr.toString()).apply();
    }

    public void clearLocalCustomServers() {
        prefs.edit()
                .putString(KEY_CUSTOM_SERVERS_JSON, "[]")
                .putBoolean(KEY_FORCE_RELAY, false)
                .apply();
    }

    /**
     * Merges Firebase-synced ICE credentials, locally persisted custom ICE servers, and
     * built-in public STUN servers into a deduplicated WebRTC {@link PeerConnection.IceServer} list.
     */
    public List<PeerConnection.IceServer> buildMergedIceServers(
            List<FirebaseSignalingRepository.IceServerCredential> firebaseCredentials
    ) {
        Map<String, FirebaseSignalingRepository.IceServerCredential> merged = new LinkedHashMap<>();

        if (firebaseCredentials != null) {
            for (FirebaseSignalingRepository.IceServerCredential cred : firebaseCredentials) {
                if (cred != null && isValidIceUrl(cred.url)) {
                    merged.put(cred.url.trim(), cred);
                }
            }
        }
        for (FirebaseSignalingRepository.IceServerCredential localCred : getLocalCustomServers()) {
            if (localCred != null && isValidIceUrl(localCred.url) && !merged.containsKey(localCred.url.trim())) {
                merged.put(localCred.url.trim(), localCred);
            }
        }

        List<PeerConnection.IceServer> iceServers = new ArrayList<>();
        for (FirebaseSignalingRepository.IceServerCredential cred : merged.values()) {
            PeerConnection.IceServer.Builder builder = PeerConnection.IceServer.builder(cred.url.trim());
            if (cred.username != null && !cred.username.isEmpty()) {
                builder.setUsername(cred.username);
            }
            if (cred.credential != null && !cred.credential.isEmpty()) {
                builder.setPassword(cred.credential);
            }
            iceServers.add(builder.createIceServer());
        }

        for (String stunUrl : DEFAULT_STUN_URLS) {
            if (!merged.containsKey(stunUrl)) {
                iceServers.add(PeerConnection.IceServer.builder(stunUrl).createIceServer());
            }
        }
        return iceServers;
    }

    public String getSummaryLabel() {
        List<FirebaseSignalingRepository.IceServerCredential> custom = getLocalCustomServers();
        int turnCount = 0;
        for (FirebaseSignalingRepository.IceServerCredential c : custom) {
            String lower = c.url.trim().toLowerCase(Locale.US);
            if (lower.startsWith("turn:") || lower.startsWith("turns:")) {
                turnCount++;
            }
        }
        return "Active ICE: " + DEFAULT_STUN_URLS.length + " Default STUN · "
                + custom.size() + " Custom (" + turnCount + " TURN)"
                + (isForceRelayOnly() ? " · Policy: RELAY" : " · Policy: ALL");
    }
}
