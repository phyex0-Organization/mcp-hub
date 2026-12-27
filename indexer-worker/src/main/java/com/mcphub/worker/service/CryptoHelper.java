package com.mcphub.worker.service;

import com.mcphub.worker.config.WorkerProperties;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

@Service
public class CryptoHelper {
    private final byte[] aesKey;

    public CryptoHelper(WorkerProperties props) {
        String raw = props.masterEncryptionKey();
        if (raw != null && !raw.isBlank()) {
            try {
                this.aesKey = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        } else {
            this.aesKey = null;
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
}
