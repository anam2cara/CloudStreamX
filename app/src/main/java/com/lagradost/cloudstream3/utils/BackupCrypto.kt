package com.lagradost.cloudstream3.utils

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@Serializable
data class EncryptedBackupEnvelope(
    @SerialName("format") val format: String,
    @SerialName("version") val version: Int,
    @SerialName("kdf") val kdf: String,
    @SerialName("iterations") val iterations: Int,
    @SerialName("salt") val salt: String,
    @SerialName("cipher") val cipher: String,
    @SerialName("iv") val iv: String,
    @SerialName("payload") val payload: String,
)

object BackupCrypto {
    const val FORMAT = "cloudstreamx-backup"
    const val VERSION = 2
    const val KDF = "PBKDF2WithHmacSHA1"
    const val CIPHER = "AES/GCM/NoPadding"
    const val ITERATIONS = 210_000

    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12

    private val secureRandom = SecureRandom()

    fun encrypt(plainText: String, passphrase: CharArray): EncryptedBackupEnvelope {
        require(passphrase.size >= 8) { "Backup passphrase must contain at least 8 characters" }

        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val key = deriveKey(passphrase, salt, ITERATIONS)

        val encrypted = Cipher.getInstance(CIPHER).run {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            doFinal(plainText.toByteArray(Charsets.UTF_8))
        }

        return EncryptedBackupEnvelope(
            format = FORMAT,
            version = VERSION,
            kdf = KDF,
            iterations = ITERATIONS,
            salt = encode(salt),
            cipher = CIPHER,
            iv = encode(iv),
            payload = encode(encrypted),
        )
    }

    fun decrypt(envelope: EncryptedBackupEnvelope, passphrase: CharArray): String {
        require(envelope.format == FORMAT) { "Unsupported backup format" }
        require(envelope.version == VERSION) { "Unsupported backup version" }
        require(envelope.kdf == KDF) { "Unsupported backup key derivation" }
        require(envelope.cipher == CIPHER) { "Unsupported backup cipher" }
        require(envelope.iterations >= 100_000) { "Unsafe backup key derivation parameters" }

        val salt = decode(envelope.salt)
        val iv = decode(envelope.iv)
        val encrypted = decode(envelope.payload)
        require(salt.size >= SALT_BYTES) { "Invalid backup salt" }
        require(iv.size == IV_BYTES) { "Invalid backup IV" }

        val key = deriveKey(passphrase, salt, envelope.iterations)
        val plain = Cipher.getInstance(CIPHER).run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            doFinal(encrypted)
        }
        return plain.toString(Charsets.UTF_8)
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        return try {
            val bytes = SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
            SecretKeySpec(bytes, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun decode(value: String): ByteArray = Base64.getDecoder().decode(value)
}
