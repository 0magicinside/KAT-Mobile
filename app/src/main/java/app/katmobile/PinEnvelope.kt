package app.katmobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.*
import javax.crypto.spec.*

internal object PinEnvelope {
    private const val ALIAS = "kat-app-vault-1"
    private val rng = SecureRandom()
    fun random(size: Int) = ByteArray(size).also(rng::nextBytes)
    fun recoveryCode() = random(16).joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
    fun delaySeconds(n: Int) = when {
        n >= 10 -> 1800
        n >= 5 -> 300
        n >= 3 -> 30
        else -> 0
    }
    private fun device(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "Device key unavailable" }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        }.generateKey()
    }
    private fun derive(secret: String, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(secret.toCharArray(), salt, 600_000, 256)
        return try {
            val raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            try { SecretKeySpec(raw, "AES") } finally { raw.fill(0) }
        } finally { spec.clearPassword() }
    }
    private fun seal(data: ByteArray, key: SecretKey, purpose: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(purpose.toByteArray())
        return cipher.iv + cipher.doFinal(data)
    }
    private fun open(data: ByteArray, key: SecretKey, purpose: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(purpose.toByteArray())
        return cipher.doFinal(data, 12, data.size - 12)
    }
    fun wrap(master: ByteArray, secret: String, purpose: String): String {
        val salt = random(16)
        val inner = seal(master, derive(secret, salt), purpose)
        return Base64.encodeToString(seal(salt + inner, device(true), purpose), Base64.NO_WRAP)
    }
    fun unwrap(blob: String, secret: String, purpose: String): ByteArray? {
        val plain = open(Base64.decode(blob, Base64.NO_WRAP), device(false), purpose)
        val key = derive(secret, plain.copyOf(16))
        return try { open(plain.copyOfRange(16, plain.size), key, purpose) }
        catch (_: BadPaddingException) { null }
    }
}
