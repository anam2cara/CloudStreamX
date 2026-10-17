package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupCryptoTest {
    @Test
    fun encryptedBackupRoundTripsWithoutExposingPlaintext() {
        val secret = """{"auth_tokens":"sensitive-token","plugin":"Example"}"""
        val envelope = BackupCrypto.encrypt(secret, "correct horse battery staple".toCharArray())

        assertNotEquals(secret, envelope.payload)
        assertEquals(secret, BackupCrypto.decrypt(envelope, "correct horse battery staple".toCharArray()))
    }

    @Test
    fun wrongPassphraseCannotDecryptBackup() {
        val envelope = BackupCrypto.encrypt("secret", "correct horse battery staple".toCharArray())

        assertThrows(Exception::class.java) {
            BackupCrypto.decrypt(envelope, "incorrect passphrase".toCharArray())
        }
    }

    @Test
    fun tamperedBackupCannotDecrypt() {
        val envelope = BackupCrypto.encrypt("secret", "correct horse battery staple".toCharArray())
        val tampered = envelope.copy(payload = envelope.payload.dropLast(2) + "AA")

        assertThrows(Exception::class.java) {
            BackupCrypto.decrypt(tampered, "correct horse battery staple".toCharArray())
        }
    }
}
