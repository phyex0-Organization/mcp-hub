package com.mcphub.router.service;

import com.mcphub.router.config.HubProperties;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

@Service
public class CryptoService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final byte[] aesKey;

    public CryptoService(HubProperties props) {
        String rawKey = props.masterEncryptionKey();
        if (rawKey != null && !rawKey.isBlank()) {
            this.aesKey = sha256Bytes(rawKey);
        } else {
            this.aesKey = null;
        }
    }

    public String hashPassword(String raw) {
        return passwordEncoder.encode(raw);
    }

    public boolean verifyPassword(String raw, String encoded) {
        return passwordEncoder.matches(raw, encoded);
    }

    public String sha256Hex(String input) {
        byte[] digest = sha256Bytes(input);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    public String generateApiKey(String workspaceId) {
        String slug = workspaceId == null ? "hub" : workspaceId.replaceAll("[^a-zA-Z0-9]", "");
        if (slug.length() > 8) slug = slug.substring(0, 8);
        if (slug.isEmpty()) slug = "hub";
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return "mcp_" + slug + "_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank()) return null;
        if (aesKey == null) return "plain:" + plaintext;
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(128, iv));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return "gcm:" + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public String decrypt(String stored) {
        if (stored == null || stored.isBlank()) return null;
        if (stored.startsWith("plain:")) return stored.substring(6);
        if (stored.startsWith("gcm:") && aesKey != null) {
            try {
                byte[] all = Base64.getDecoder().decode(stored.substring(4));
                byte[] iv = new byte[12];
                byte[] ct = new byte[all.length - 12];
                System.arraycopy(all, 0, iv, 0, 12);
                System.arraycopy(all, 12, ct, 0, ct.length);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new GCMParameterSpec(128, iv));
                return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return null;
            }
        }
        return stored;
    }

    private static byte[] sha256Bytes(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
