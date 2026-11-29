package com.ronremote.security;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.concurrent.atomic.AtomicLong;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Authenticated AEAD AES-256-GCM frame cipher for WebRTC DataChannel transport.
 * Uses a 4-byte random salt + 8-byte monotonic counter as the 12-byte GCM IV
 * to guarantee nonce uniqueness and protect against replay attacks.
 */
public class SessionCipher {

    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;

    private final SecretKey sessionKey;
    private final byte[] ivPrefix = new byte[4];
    private final AtomicLong sendSequence = new AtomicLong(1L);
    private final AtomicLong lastReceivedSequence = new AtomicLong(0L);

    public SessionCipher(SecretKey sessionKey) {
        this.sessionKey = sessionKey;
        new SecureRandom().nextBytes(ivPrefix);
    }

    public byte[] encryptFrame(byte channelType, byte[] plaintext) throws Exception {
        long seq = sendSequence.getAndIncrement();
        byte[] iv = new byte[IV_LENGTH];
        System.arraycopy(ivPrefix, 0, iv, 0, 4);
        ByteBuffer.wrap(iv, 4, 8).putLong(seq);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, sessionKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
        cipher.updateAAD(new byte[]{channelType});
        byte[] ciphertext = cipher.doFinal(plaintext);

        ByteBuffer out = ByteBuffer.allocate(1 + IV_LENGTH + ciphertext.length);
        out.put(channelType);
        out.put(iv);
        out.put(ciphertext);
        return out.array();
    }

    public DecryptedFrame decryptFrame(byte[] packet) throws Exception {
        if (packet == null || packet.length < 1 + IV_LENGTH + 16) {
            throw new SecurityException("Encrypted frame truncated");
        }
        ByteBuffer in = ByteBuffer.wrap(packet);
        byte channelType = in.get();
        byte[] iv = new byte[IV_LENGTH];
        in.get(iv);
        long seq = ByteBuffer.wrap(iv, 4, 8).getLong();
        if (seq <= lastReceivedSequence.get()) {
            throw new SecurityException("Replay frame detected: sequence " + seq);
        }
        byte[] ciphertext = new byte[in.remaining()];
        in.get(ciphertext);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, sessionKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
        cipher.updateAAD(new byte[]{channelType});
        byte[] plaintext = cipher.doFinal(ciphertext);
        lastReceivedSequence.set(seq);
        return new DecryptedFrame(channelType, plaintext);
    }

    public static final class DecryptedFrame {
        public final byte channelType;
        public final byte[] payload;

        public DecryptedFrame(byte channelType, byte[] payload) {
            this.channelType = channelType;
            this.payload = payload;
        }
    }
}
