package com.exam.service;

import com.exam.config.AppProperties;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

@Service
public class FaceCryptoService {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH_BYTES = 12;
    private static final int TAG_LENGTH_BITS = 128;

    public record EncryptedData(byte[] cipherText, byte[] iv, String keyVersion) {
    }

    private final SecretKeySpec secretKey;
    private final String keyVersion;
    private final SecureRandom secureRandom = new SecureRandom();

    public FaceCryptoService(AppProperties appProperties) {
        byte[] keyBytes = Base64.getDecoder().decode(appProperties.getCrypto().getAesKeyBase64().trim());
        if (keyBytes.length != 32) {
            throw new IllegalStateException("Khóa AES-256 phải đúng 32 bytes (nhận được " + keyBytes.length + " bytes).");
        }
        this.secretKey = new SecretKeySpec(keyBytes, "AES");
        this.keyVersion = appProperties.getCrypto().getKeyVersion();
    }

    public byte[] encryptWithEmbeddedIv(byte[] plainBytes) {
        EncryptedData data = encryptSeparateIv(plainBytes);
        byte[] combined = new byte[IV_LENGTH_BYTES + data.cipherText().length];
        System.arraycopy(data.iv(), 0, combined, 0, IV_LENGTH_BYTES);
        System.arraycopy(data.cipherText(), 0, combined, IV_LENGTH_BYTES, data.cipherText().length);
        return combined;
    }

    public byte[] decryptWithEmbeddedIv(byte[] payload) {
        if (payload == null || payload.length <= IV_LENGTH_BYTES) {
            throw new IllegalArgumentException("Dữ liệu mã hóa không hợp lệ.");
        }
        byte[] iv = Arrays.copyOfRange(payload, 0, IV_LENGTH_BYTES);
        byte[] cipherText = Arrays.copyOfRange(payload, IV_LENGTH_BYTES, payload.length);
        return decryptSeparateIv(cipherText, iv);
    }

    public EncryptedData encryptSeparateIv(byte[] plainBytes) {
        try {
            byte[] iv = new byte[IV_LENGTH_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] cipherText = cipher.doFinal(plainBytes);
            return new EncryptedData(cipherText, iv, keyVersion);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Lỗi mã hóa dữ liệu khuôn mặt", ex);
        }
    }

    public byte[] decryptSeparateIv(byte[] cipherText, byte[] iv) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, secretKey, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            return cipher.doFinal(cipherText);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Lỗi giải mã dữ liệu khuôn mặt", ex);
        }
    }

    public String getKeyVersion() {
        return keyVersion;
    }
}
