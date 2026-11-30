package com.onelifestack.android.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small secrets (the vault root, the bearer token, the device's long-term key seeds) wrapped with an AES-256-GCM key
 * that never leaves Android Keystore, stored in private SharedPreferences. Backups are off (allowBackup=false) and
 * data_extraction_rules.xml excludes this file from cloud backup and device transfer, so the wrapped values stay
 * on this phone. Each value's name is its AAD, so a blob copied under another name does not open.
 *
 * Writes are synchronous (`commit`) and [putAll] writes several values in one edit, so a one-shot token and the root
 * it came with reach the disk together or not at all. A failed write throws, but SharedPreferences has already
 * changed its in-memory copy and does not roll it back: treat the exception as fatal for the flow and do not read
 * the values back in this process. Keystore calls are slow, so stay off the main thread.
 */
class SecretStore internal constructor(context: Context, file: String, private val alias: String) {
    constructor(context: Context) : this(context, FILE, ALIAS)

    private val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)

    fun put(name: String, value: ByteArray) = putAll(mapOf(name to value))

    /** Throws if the values could not be written to disk. */
    fun putAll(values: Map<String, ByteArray>) {
        val key = key(alias)
        val edit = prefs.edit()
        for ((name, value) in values) edit.putString(name, Base64.encodeToString(wrap(key, name, value), Base64.NO_WRAP))
        check(edit.commit()) { "secret_store_write_failed" }
    }

    /** Null when absent. Throws if the stored blob no longer opens (for example the Keystore key was lost). */
    fun get(name: String): ByteArray? {
        val text = prefs.getString(name, null) ?: return null
        val blob = Base64.decode(text, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(128, blob, 0, 12))
        c.updateAAD(name.encodeToByteArray())
        return c.doFinal(blob, 12, blob.size - 12)
    }

    fun remove(name: String) {
        check(prefs.edit().remove(name).commit()) { "secret_store_write_failed" }
    }

    private fun wrap(key: SecretKey, name: String, value: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key)
        c.updateAAD(name.encodeToByteArray())
        return c.iv + c.doFinal(value)
    }

    companion object {
        const val FILE = "ols_secrets"
        private const val ALIAS = "ols-secrets-v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        const val ROOT = "vault_root"
        const val TOKEN = "bearer_token"
        const val BOX_SEED = "device_box_seed"
        const val SIGN_SEED = "device_sign_seed"

        /**
         * Process-wide: two first calls racing on separate instances must not both create the alias, or the second
         * key replaces the first and everything wrapped with it is lost.
         */
        @Synchronized
        private fun key(alias: String): SecretKey {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(alias, null) as SecretKey?)?.let { return it }
            val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            gen.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return gen.generateKey()
        }
    }
}
