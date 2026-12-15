package com.example.omnidex

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Passphrase-based AES-GCM encryption for the exported login session file. */
object SessionCrypto {
    private const val PREFIX = "OMNI1:"

    private fun key(pass: String, salt: ByteArray) = SecretKeySpec(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec(pass.toCharArray(), salt, 120_000, 256)).encoded, "AES"
    )

    fun encrypt(plain: String, pass: String): String {
        val r = SecureRandom()
        val salt = ByteArray(16).also { r.nextBytes(it) }
        val iv = ByteArray(12).also { r.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(pass, salt), GCMParameterSpec(128, iv))
        return PREFIX + Base64.encodeToString(salt + iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(text: String, pass: String): String {
        require(text.trim().startsWith(PREFIX)) { "Not an Omnidex session file" }
        val all = Base64.decode(text.trim().removePrefix(PREFIX), Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(pass, all.copyOfRange(0, 16)), GCMParameterSpec(128, all.copyOfRange(16, 28)))
        return String(c.doFinal(all, 28, all.size - 28))
    }
}
