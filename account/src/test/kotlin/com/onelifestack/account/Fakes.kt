package com.onelifestack.account

import kotlinx.coroutines.CompletableDeferred
import java.io.IOException

/** [Secrets] in memory, as the app's JVM tests use. */
class MemorySecrets : Secrets {
    val values = LinkedHashMap<String, ByteArray>()
    override fun get(name: String): ByteArray? = synchronized(values) { values[name]?.copyOf() }
    override fun putAll(values: Map<String, ByteArray>) = synchronized(this.values) { this.values.putAll(values) }
    override fun remove(vararg names: String) = synchronized(values) { names.forEach { values.remove(it) } }
    override fun clear() = synchronized(values) { values.clear() }
}

/** The accounts host's token endpoint, scripted. */
class FakeTokenEndpoint : TokenEndpoint {
    val exchanges = mutableListOf<List<String>>()
    val refreshes = mutableListOf<String>()
    var next: () -> Tokens = { Tokens(access = jwt("user-1"), refresh = "r1", expiresInSec = 900) }
    var refreshAnswer: suspend (String) -> Tokens = { Tokens(access = jwt("user-1", n = refreshes.size), refresh = "r${refreshes.size + 1}", expiresInSec = 900) }
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun exchange(code: String, verifier: String, redirectUri: String): Tokens {
        exchanges += listOf(code, verifier, redirectUri)
        return next()
    }

    override suspend fun refresh(refreshToken: String): Tokens {
        synchronized(refreshes) { refreshes += refreshToken }
        gate?.await()
        return refreshAnswer(refreshToken)
    }

    companion object {
        /** An unsigned JWT-shaped token whose payload names [sub] (the client never checks the signature). */
        fun jwt(sub: String, n: Int = 0): String {
            val enc = java.util.Base64.getUrlEncoder().withoutPadding()
            val head = enc.encodeToString("""{"alg":"RS256"}""".toByteArray())
            val body = enc.encodeToString("""{"sub":"$sub","n":$n}""".toByteArray())
            return "$head.$body.sig"
        }

        fun offline(): Nothing = throw IOException("offline")
    }
}

val ENDPOINTS = Endpoints(
    issuer = "https://accounts.test",
    authorization = "https://accounts.test/oauth2/authorize",
    token = "https://accounts.test/oauth2/token",
)
