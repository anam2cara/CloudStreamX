package com.lagradost.cloudstream3.utils

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object BackupPassphraseStore {
    private const val KEY_ALIAS = "cloudstreamx_backup_passphrase"
    private const val PREFS_NAME = "cloudstreamx_secure_backup"
    private const val PREF_IV = "iv"
    private const val PREF_PAYLOAD = "payload"
    private const val CIPHER = "AES/GCM/NoPadding"

    fun save(context: Context, passphrase: CharArray) {
        require(passphrase.isNotEmpty())
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(String(passphrase).toByteArray(Charsets.UTF_8))

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(PREF_IV, Base64.getEncoder().encodeToString(cipher.iv))
            putString(PREF_PAYLOAD, Base64.getEncoder().encodeToString(encrypted))
        }
    }

    fun load(context: Context): CharArray? {
        return runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val iv = prefs.getString(PREF_IV, null)?.let(Base64.getDecoder()::decode)
                ?: return null
            val encrypted = prefs.getString(PREF_PAYLOAD, null)?.let(Base64.getDecoder()::decode)
                ?: return null

            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = keyStore.getKey(KEY_ALIAS, null) as? SecretKey ?: return null
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(encrypted).toString(Charsets.UTF_8).toCharArray()
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        return KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        ).apply {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }
}
