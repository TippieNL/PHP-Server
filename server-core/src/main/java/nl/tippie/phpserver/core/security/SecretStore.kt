package nl.tippie.phpserver.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores credentials (database root password, later FTP passwords) encrypted
 * with an AES-256-GCM key that lives in the Android Keystore and never leaves it.
 */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)

    /**
     * Returns the secret, or null when it was never stored. A stored value that
     * cannot be decrypted throws [IllegalStateException] instead of looking
     * "missing": silently generating a new database password would lock the app
     * out of its own MariaDB.
     */
    fun get(name: String): String? {
        val blob = prefs.getString(name, null) ?: return null
        return try {
            val raw = Base64.decode(blob, Base64.NO_WRAP)
            val iv = raw.copyOfRange(0, IV_LEN)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(raw, IV_LEN, raw.size - IV_LEN), Charsets.UTF_8)
        } catch (e: Exception) {
            throw IllegalStateException("Stored secret '$name' cannot be decrypted (Android Keystore key unavailable)", e)
        }
    }

    fun put(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        // commit(), not apply(): a database password must be on disk before it is used.
        check(prefs.edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).commit()) { "Could not store secret '$name'" }
    }

    fun getOrCreate(name: String, generator: () -> String): String = get(name) ?: generator().also { put(name, it) }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    companion object {
        const val MARIADB_ROOT_PASSWORD = "mariadb_root_password"
        private const val ALIAS = "phpserver_secrets"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_LEN = 12

        /** Alphanumeric only, so it is safe inside SQL and option files without escaping. */
        fun randomPassword(length: Int = 24): String {
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
            val rnd = SecureRandom()
            return (1..length).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
        }
    }
}
