package com.onelifestack.android.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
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
 * Where the key lives: Keystore puts it in the phone's TEE when there is one, and in software otherwise (old or
 * cheap phones, emulators). StrongBox is not requested: it is missing on most phones and far slower, and the values
 * are also protected by the app sandbox. Nothing here proves which one a phone used.
 *
 * A lost key (the alias is gone, or unwrapping fails) is [SecretsLost], never a new key: [get] does not create one,
 * so the values wrapped with the old key are not silently orphaned. The app then wipes and asks to sign in again.
 * Keystore's unchecked `ProviderException` is left as it is: some are transient (keystore busy or restarting), and
 * wiping on one would lose an account whose recovery code was never kept. The app offers "Try again" for those.
 *
 * Writes are synchronous (`commit`) and [putAll] writes several values in one edit, so a one-shot token and the root
 * it came with reach the disk together or not at all. A failed write throws, but SharedPreferences has already
 * changed its in-memory copy and does not roll it back: treat the exception as fatal for the flow and do not read
 * the values back in this process. Keystore calls are slow, so stay off the main thread.
 */
class SecretStore internal constructor(context: Context, file: String, private val alias: String) : Secrets {
    constructor(context: Context) : this(context, FILE, ALIAS)

    private val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)

    fun put(name: String, value: ByteArray) = putAll(mapOf(name to value))

    /** Throws if the values could not be written to disk, or [SecretsLost] if values exist but the key is gone. */
    override fun putAll(values: Map<String, ByteArray>) {
        val key = keyForWrite(alias) { prefs.all.isEmpty() }
        val edit = prefs.edit()
        for ((name, value) in values) edit.putString(name, Base64.encodeToString(wrap(key, name, value), Base64.NO_WRAP))
        check(edit.commit()) { "secret_store_write_failed" }
    }

    /** Null when absent. [SecretsLost] if the stored blob no longer opens (for example the Keystore key was lost). */
    override fun get(name: String): ByteArray? {
        val text = prefs.getString(name, null) ?: return null
        val key = existingKey(alias) ?: throw SecretsLost()
        return try {
            val blob = Base64.decode(text, Base64.NO_WRAP)
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12))
            c.updateAAD(name.encodeToByteArray())
            c.doFinal(blob, 12, blob.size - 12)
        } catch (e: GeneralSecurityException) { // bad tag, permanently invalidated key, unrecoverable key
            throw SecretsLost(e)
        } catch (e: IllegalArgumentException) { // a mangled blob
            throw SecretsLost(e)
        }
    }

    override fun remove(vararg names: String) {
        val edit = prefs.edit()
        names.forEach { edit.remove(it) }
        check(edit.commit()) { "secret_store_write_failed" }
    }

    override fun clear() {
        check(prefs.edit().clear().commit()) { "secret_store_write_failed" }
        deleteKey(alias)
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
        const val ROOT = Secrets.ROOT
        const val TOKEN = Secrets.TOKEN
        const val BOX_SEED = Secrets.BOX_SEED
        const val SIGN_SEED = Secrets.SIGN_SEED

        private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

        @Synchronized
        private fun existingKey(alias: String): SecretKey? =
            try {
                keyStore().getKey(alias, null) as SecretKey?
            } catch (e: GeneralSecurityException) {
                throw SecretsLost(e)
            }

        /**
         * Process-wide: two first calls racing on separate instances must not both create the alias, or the second
         * key replaces the first and everything wrapped with it is lost. A key is made only while nothing is stored;
         * values without their key are [SecretsLost]. One lock covers the check and the creation, and a key always
         * exists before the values it wraps are written, so a racing first write never looks lost.
         */
        @Synchronized
        private fun keyForWrite(alias: String, nothingStored: () -> Boolean): SecretKey {
            existingKey(alias)?.let { return it }
            if (!nothingStored()) throw SecretsLost()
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

        @Synchronized
        internal fun deleteKey(alias: String) {
            val ks = keyStore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        }
    }
}
