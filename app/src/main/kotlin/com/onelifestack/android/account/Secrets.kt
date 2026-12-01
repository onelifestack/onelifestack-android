package com.onelifestack.android.account

/**
 * The stored values can no longer be read: the Keystore key that wraps them is gone or unusable (a factory reset of
 * the key store, an OEM bug, a restore onto another phone). The values are useless without it, so the app wipes them
 * and asks the person to sign in again ([Session.start]).
 */
class SecretsLost(cause: Throwable? = null) : Exception("secrets_lost", cause)

/** Small wrapped values on this phone ([SecretStore]); an interface so the flows can be tested on the JVM. */
interface Secrets {
    /** Null when absent. Throws [SecretsLost] when a stored value can no longer be unwrapped. */
    fun get(name: String): ByteArray?

    /** All values reach the disk together, or the call throws. */
    fun putAll(values: Map<String, ByteArray>)

    fun remove(vararg names: String)

    /** Every value and the wrapping key. */
    fun clear()

    fun getString(name: String): String? = get(name)?.decodeToString()

    companion object {
        const val ROOT = "vault_root"
        const val TOKEN = "bearer_token"
        const val BOX_SEED = "device_box_seed"
        const val SIGN_SEED = "device_sign_seed"
        const val DEVICE_ID = "device_id"
        const val USER_ID = "user_id"
        const val EMAIL = "account_email"

        /** Set while a new account's recovery code is not confirmed yet; the app resumes on the code screen. */
        const val CODE_PENDING = "recovery_code_pending"

        /** The last re-bind `at` sent: the server needs each proof's `at` above the last one it accepted. */
        const val LAST_REBIND_AT = "last_rebind_at"
    }
}
