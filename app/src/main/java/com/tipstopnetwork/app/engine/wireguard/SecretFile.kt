package com.tipstopnetwork.app.engine.wireguard

import android.content.Context
import com.tipstopnetwork.app.core.AppFiles
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * A small file encrypted with an AES-GCM key that lives in the Android Keystore (never leaves the
 * device, not in backups: the file is in noBackupFilesDir and backups are off app-wide).
 *
 * Kept after the WireGuard engine was removed: Geph's account store still uses it. The keystore
 * helper that used to live in the deleted CredentialKeys.kt is inlined below so this file stays
 * self-contained.
 */
internal class SecretFile(context: Context, private val name: String, private val alias: String) {
    private val appContext = context.applicationContext
    private fun file(): File = AppFiles.file(appContext, "secrets/$name", AppFiles.NO_BACKUP_FIRST)

    @Synchronized
    fun read(): String? {
        val file = file()
        if (!file.isFile) return null
        val bytes = file.readBytes()
        if (bytes.size < 13) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, credentialKey(alias, create = false), GCMParameterSpec(128, bytes, 0, 12))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }

    @Synchronized
    fun write(text: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, credentialKey(alias, create = true))
        val out = cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
        val file = file()
        check(AppFiles.ensureParent(file)) { "Secrets directory unavailable for ${file.absolutePath}" }
        val tmp = File(file.parentFile, file.name + ".tmp")
        AppFiles.writeBytes(tmp, out)
        if (!tmp.renameTo(file)) { AppFiles.writeBytes(file, out); tmp.delete() }
    }

    @Synchronized
    fun delete() { file().delete() }

    companion object {
        private val keyLock = Any()

        /** The alias's AES key from the Android Keystore, creating it when [create] is true. */
        private fun credentialKey(alias: String, create: Boolean): SecretKey =
            synchronized(keyLock) {
                val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                val existing = store.getKey(alias, null)
                if (existing != null) {
                    check(existing is SecretKey) { "Unexpected credential key type" }
                    return@synchronized existing
                }
                check(create && !store.containsAlias(alias)) {
                    "The credential encryption key is unavailable"
                }
                val generator =
                    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                generator.init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setKeySize(256)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                )
                generator.generateKey()
            }
    }
}
