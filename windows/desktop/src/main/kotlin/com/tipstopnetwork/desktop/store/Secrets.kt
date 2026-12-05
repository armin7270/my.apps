package com.tipstopnetwork.desktop.store

import java.io.File
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.tipstopnetwork.desktop.core.CorePaths

/**
 * Machine-local secret storage (desktop stand-in for Android Keystore):
 * a random 256-bit key lives in <dataDir>/key.bin; secrets are stored in
 * the state file as AES-256-GCM ciphertext (Base64). Anyone with access to
 * both files on this machine can decrypt — same trust model as a per-user
 * Android Keystore entry for this app's own data.
 */
object Secrets {
    private val keyFile = File(CorePaths.dataDir, "key.bin")

    private val key: SecretKeySpec by lazy {
        val bytes = if (keyFile.exists() && keyFile.length() == 32L) keyFile.readBytes()
        else ByteArray(32).also { SecureRandom().nextBytes(it); keyFile.writeBytes(it) }
        SecretKeySpec(bytes, "AES")
    }

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv + ct)
    }

    fun decrypt(encoded: String): String {
        if (encoded.isEmpty()) return ""
        return runCatching {
            val raw = Base64.getDecoder().decode(encoded)
            val iv = raw.copyOfRange(0, 12)
            val ct = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrDefault("")
    }
}
