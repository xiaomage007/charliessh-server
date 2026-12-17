package com.charlie.ai.test.infrastructure.security;

import com.charlie.ai.infrastructure.security.PasswordEncryptor;
import org.junit.Assert;
import org.junit.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 密码加解密单元测试（不依赖数据库与 Spring 上下文）
 */
public class PasswordEncryptorTest {

    private static final String KEY_A = "UnitTestSecretKey-2026-A!!";
    private static final String KEY_B = "UnitTestSecretKey-2026-B!!";

    private final PasswordEncryptor encryptor = new PasswordEncryptor(KEY_A);

    @Test
    public void test_encrypt_decrypt_roundTrip() {
        String plain = "testPassword123";
        String cipher = encryptor.encrypt(plain);
        Assert.assertTrue("密文应带 ENC: 前缀", cipher.startsWith(PasswordEncryptor.CIPHER_PREFIX));
        Assert.assertEquals("解密应还原明文", plain, encryptor.decrypt(cipher));
        Assert.assertTrue("密文应被识别为已加密", encryptor.isEncrypted(cipher));
        Assert.assertTrue("密文应能解密", encryptor.canDecrypt(cipher));
    }

    @Test
    public void test_encrypt_samePlaintextDifferentCiphertext() {
        Assert.assertNotEquals("相同明文每次应产生不同密文(随机 IV)",
                encryptor.encrypt("same"), encryptor.encrypt("same"));
    }

    @Test
    public void test_isEncrypted_plaintextLookLikeBase64() {
        // 15 字符明文，Base64 可解码为 11 字节，短于 IV+Tag，不应被判为密文
        Assert.assertFalse("明文不应被判为密文", encryptor.isEncrypted("testPassword123"));
        Assert.assertFalse("私钥明文不应被判为密文",
                encryptor.isEncrypted("-----BEGIN RSA PRIVATE KEY-----\nkey\n-----END RSA PRIVATE KEY-----"));
    }

    @Test
    public void test_decrypt_plaintext_shouldThrowReadableError() {
        // 回归：明文被误标为已加密时，不再抛 NegativeArraySizeException
        try {
            encryptor.decrypt("testPassword123");
            Assert.fail("明文解密应抛异常");
        } catch (IllegalArgumentException e) {
            Assert.assertTrue("异常信息应提示重新录入密码: " + e.getMessage(),
                    e.getMessage().contains("重新录入密码"));
        }
    }

    @Test
    public void test_decrypt_legacyCipherWithoutPrefix() throws Exception {
        // 旧格式（无 ENC: 前缀）密文仍应可解密
        String legacy = legacyEncrypt(KEY_A, "legacyPassword");
        Assert.assertFalse("旧格式不应带前缀", legacy.startsWith(PasswordEncryptor.CIPHER_PREFIX));
        Assert.assertEquals("旧格式密文应可解密", "legacyPassword", encryptor.decrypt(legacy));
        Assert.assertTrue("旧格式密文应被识别为已加密", encryptor.isEncrypted(legacy));
    }

    @Test
    public void test_decrypt_withChangedKey_shouldFail() {
        String cipher = encryptor.encrypt("secret");
        PasswordEncryptor other = new PasswordEncryptor(KEY_B);
        Assert.assertFalse("换密钥后不应能解密", other.canDecrypt(cipher));
        try {
            other.decrypt(cipher);
            Assert.fail("换密钥后解密应失败");
        } catch (IllegalArgumentException e) {
            Assert.assertTrue("异常信息应提示密钥已变更: " + e.getMessage(),
                    e.getMessage().contains("密钥可能已变更"));
        }
    }

    /**
     * 按旧格式（无前缀）加密，用于验证兼容性
     */
    private String legacyEncrypt(String key, String plain) throws Exception {
        byte[] keyBytes = new byte[32];
        byte[] kb = key.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(kb, 0, keyBytes, 0, Math.min(kb.length, keyBytes.length));

        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));

        byte[] combined = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(encrypted, 0, combined, iv.length, encrypted.length);
        return Base64.getEncoder().encodeToString(combined);
    }
}
