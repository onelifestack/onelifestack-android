package com.onelifestack.account

import org.json.JSONObject

/** Whether this phone holds a OneLifeStack sign-in. Never carries a token. */
sealed interface AccountState {
    data object SignedOut : AccountState

    /** [userId] is the access token's `sub`; [email] is empty where the holder doesn't know it. */
    data class SignedIn(val userId: String, val email: String = "") : AccountState

    companion object {
        /** The JSON [com.onelifestack.account.IAccount.state] hands other apps. */
        fun toJson(s: AccountState): String = when (s) {
            SignedOut -> JSONObject().put("signedIn", false)
            is SignedIn -> JSONObject().put("signedIn", true).put("userId", s.userId).put("email", s.email)
        }.toString()

        fun fromJson(text: String?): AccountState {
            val o = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return SignedOut
            if (!o.optBoolean("signedIn", false)) return SignedOut
            val id = o.optString("userId").ifEmpty { return SignedOut }
            return SignedIn(id, o.optString("email"))
        }
    }
}

/** The `sub` of a JWT access token (its payload read, not verified: only our API trusts it, after checking it). */
internal fun subjectOf(jwt: String): String? {
    val payload = jwt.split('.').getOrNull(1) ?: return null
    return try {
        val text = java.util.Base64.getUrlDecoder().decode(payload.trimEnd('=')).decodeToString()
        JSONObject(text).optString("sub").ifEmpty { null }
    } catch (e: Exception) {
        null
    }
}
