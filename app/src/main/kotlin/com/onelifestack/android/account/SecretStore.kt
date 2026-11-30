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
 * that never leaves Android Keystore, stored in private SharedPreferences. Backups and device transfer are off for the
 * whole app (AndroidManifest allowBackup=false, data_extraction_rules.xml), so the wrapped values stay on this phone.
 * Each value's name is its AAD, so a blob copied under another name does not open.
 */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("ols_secrets", Context.MODE_PRIVATE)

    fun put(name: String, value: ByteArray) {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        c.updateAAD(name.encodeToByteArray())
        val blob = c.iv + c.doFinal(value)
        prefs.edit().putString(name, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    /** Null when absent. Throws if the stored blob no longer opens (for example the Keystore key was lost). */
    fun get(name: String): ByteArray? {
        val text = prefs.getString(name, null) ?: return null
        val blob = Base64.decode(text, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob, 0, 12))
        c.updateAAD(name.encodeToByteArray())
        return c.doFinal(blob, 12, blob.size - 12)
    }

    fun remove(name: String) = prefs.edit().remove(name).apply()

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as SecretKey?)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    companion object {
        private const val ALIAS = "ols-secrets-v1"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        const val ROOT = "vault_root"
        const val TOKEN = "bearer_token"
        const val BOX_SEED = "device_box_seed"
        const val SIGN_SEED = "device_sign_seed"
    }
}
