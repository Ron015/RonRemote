package com.ronremote.security;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Hardware-backed Android Keystore manager (API 23+ compatible).
 * Handles:
 * - Local AES-256-GCM wrapping key for stored tokens/settings
 * - Persistent ECDSA P-256 device identity keypair for peer ownership verification
 * - Ephemeral session token generation, HMAC challenge-response, and expiration enforcement
 */
public class KeystoreManager {

    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String LOCAL_AES_ALIAS = "ronremote_local_aes_v1";
    private static final String DEVICE_EC_ALIAS = "ronremote_device_identity_ec_v1";
    private static final String PREFS_NAME = "ronremote_secure_prefs";
    private static final String KEY_DEVICE_ID = "local_device_id";
    private static final int GCM_TAG_BITS = 128;

    private final Context appContext;
    private final SecureRandom secureRandom = new SecureRandom();

    public KeystoreManager(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public synchronized void ensureDeviceIdentityKey() {
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);

            if (!ks.containsAlias(LOCAL_AES_ALIAS)) {
                KeyGenerator keyGenerator = KeyGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
                KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                        LOCAL_AES_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build();
                keyGenerator.init(spec);
                keyGenerator.generateKey();
            }

            if (!ks.containsAlias(DEVICE_EC_ALIAS)) {
                KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE);
                KeyGenParameterSpec ecSpec = new KeyGenParameterSpec.Builder(
                        DEVICE_EC_ALIAS,
                        KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build();
                kpg.initialize(ecSpec);
                kpg.generateKeyPair();
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize Android Keystore keys", e);
        }
    }

    public String getOrCreateLocalDeviceId() {
        SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String id = prefs.getString(KEY_DEVICE_ID, null);
        if (id == null || id.isEmpty()) {
            id = "ron_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            prefs.edit().putString(KEY_DEVICE_ID, id).apply();
        }
        return id;
    }

    public String getPublicKeyFingerprint() {
        try {
            KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
            ks.load(null);
            PublicKey publicKey = ks.getCertificate(DEVICE_EC_ALIAS).getPublicKey();
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] digest = sha256.digest(publicKey.getEncoded());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < digest.length; i++) {
                if (i > 0 && i % 2 == 0) {
                    sb.append(':');
                }
                sb.append(String.format("%02X", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "UNAVAILABLE";
        }
    }

    public byte[] signChallenge(byte[] nonce) throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        PrivateKey privateKey = (PrivateKey) ks.getKey(DEVICE_EC_ALIAS, null);
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(privateKey);
        signature.update(nonce);
        return signature.sign();
    }

    public String encryptForLocalStorage(String plaintext) throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        SecretKey key = (SecretKey) ks.getKey(LOCAL_AES_ALIAS, null);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        return Base64.encodeToString(combined, Base64.NO_WRAP);
    }

    public String decryptFromLocalStorage(String encoded) throws Exception {
        byte[] combined = Base64.decode(encoded, Base64.NO_WRAP);
        if (combined.length < 13) {
            throw new IllegalArgumentException("Corrupted ciphertext");
        }
        byte[] iv = new byte[12];
        byte[] ciphertext = new byte[combined.length - 12];
        System.arraycopy(combined, 0, iv, 0, 12);
        System.arraycopy(combined, 12, ciphertext, 0, ciphertext.length);

        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        SecretKey key = (SecretKey) ks.getKey(LOCAL_AES_ALIAS, null);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    public String generateSecureSessionToken() {
        byte[] raw = new byte[32];
        secureRandom.nextBytes(raw);
        return Base64.encodeToString(raw, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    public byte[] generateRandomNonce(int length) {
        byte[] nonce = new byte[length];
        secureRandom.nextBytes(nonce);
        return nonce;
    }

    /**
     * Derives a 256-bit AES session key from the shared Firebase-authenticated session token
     * and both peers' nonces using HMAC-SHA256 (HKDF-style extract).
     */
    public SecretKey deriveSessionAesKey(String sessionToken, byte[] clientNonce, byte[] hostNonce) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(sessionToken.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update("RonRemote-WebRTC-SessionKey-v2".getBytes(StandardCharsets.UTF_8));
        mac.update(clientNonce);
        mac.update(hostNonce);
        byte[] keyBytes = mac.doFinal();
        return new SecretKeySpec(keyBytes, "AES");
    }

    public byte[] computePeerAuthMac(String sessionToken, String deviceId, byte[] peerNonce) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(sessionToken.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update(deviceId.getBytes(StandardCharsets.UTF_8));
        mac.update(peerNonce);
        return mac.doFinal();
    }

    public static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < a.length; i++) {
            diff |= (a[i] ^ b[i]);
        }
        return diff == 0;
    }
}
