package com.onelifestack.android.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** In-memory [Secrets]; [lost] makes every read and write behave like a phone whose Keystore key is gone. */
class MemorySecrets : Secrets {
    val values = LinkedHashMap<String, ByteArray>()
    var lost = false
    var cleared = 0

    override fun get(name: String): ByteArray? {
        if (lost && values.isNotEmpty()) throw SecretsLost()
        return values[name]?.copyOf()
    }

    override fun putAll(values: Map<String, ByteArray>) {
        if (lost && this.values.isNotEmpty()) throw SecretsLost()
        values.forEach { (k, v) -> this.values[k] = v.copyOf() }
    }

    /** A failed `commit()` on remove (SecretStore throws then). */
    var removeFails = false

    override fun remove(vararg names: String) {
        if (removeFails) throw IllegalStateException("commit failed")
        names.forEach { values.remove(it) }
    }

    override fun clear() {
        values.clear()
        lost = false
        cleared++
    }
}

class SessionStartTest {
    private fun full() = MemorySecrets().apply {
        putAll(
            mapOf(
                Secrets.ROOT to ByteArray(16),
                Secrets.TOKEN to "t".encodeToByteArray(),
                Secrets.USER_ID to "u1".encodeToByteArray(),
                Secrets.EMAIL to "a@example.com".encodeToByteArray(),
                Secrets.DEVICE_ID to "d1".encodeToByteArray(),
                Secrets.BOX_SEED to ByteArray(32) { 1 },
                Secrets.SIGN_SEED to ByteArray(32) { 2 },
            ),
        )
    }

    @Test fun nothingStoredIsWelcome() {
        assertEquals(Session.Start.Welcome, Session.start(MemorySecrets()))
    }

    @Test fun aRootAndATokenAreSignedIn() {
        val s = Session.start(full())
        assertTrue(s is Session.Start.SignedIn)
        assertEquals("a@example.com", (s as Session.Start.SignedIn).account.email)
    }

    @Test fun aRootWithoutATokenAsksToSignInAgainAndKeepsTheDevice() {
        val secrets = full().apply { remove(Secrets.TOKEN) }
        assertEquals(Session.Start.SignInAgain("a@example.com"), Session.start(secrets))
        assertEquals(0, secrets.cleared)
    }

    /** Review fix (d): a lost Keystore key wipes the store and says so, instead of crashing or starting blank. */
    @Test fun lostSecretsAreWipedAndReported() {
        val secrets = full().apply { lost = true }
        assertEquals(Session.Start.Lost, Session.start(secrets))
        assertEquals(1, secrets.cleared)
        assertEquals(Session.Start.Welcome, Session.start(secrets))
    }
}
