package com.onelifestack.wellbeing.data

import com.onelifestack.wellbeing.MemorySecrets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The local database never stays open under a key the secrets no longer hold (the main app's test, no account). */
class KeyedOpenerTest {
    /** A database file on "disk": the key it was made with, and whether it is open. */
    class FakeDb(val key: ByteArray) { var open = true }

    private val secrets = MemorySecrets()
    private var file: ByteArray? = null // the key the file on disk was made with
    private var deletes = 0
    private var n = 0
    private var resets = 0
    private val opener = KeyedOpener(
        name = LocalDb.KEY,
        open = { key ->
            val f = file
            check(f == null || f.contentEquals(key)) { "a file made with another key can't be opened" }
            file = key.copyOf()
            FakeDb(key.copyOf())
        },
        close = { it.open = false },
        deleteFile = { file = null; deletes++ },
        newKey = { ByteArray(32) { (++n).toByte() } },
        fileExists = { file != null },
        reset = { resets++ },
    )

    @Test fun aFirstStartIsNoReset() {
        opener.get(secrets)
        opener.get(secrets)
        assertEquals(0, resets)
    }

    @Test fun aFileLeftWithoutItsKeyIsAResetOnce() {
        opener.get(secrets)
        secrets.clear() // the Keystore key went, and the values it wrapped with it
        opener.get(secrets)
        assertEquals(1, resets) // the history on this phone was deleted: the person is told
        opener.get(secrets)
        assertEquals(1, resets)
    }

    @Test fun aKeyStoreThatCantBeReadIsClearedAndIsAReset() {
        opener.get(secrets)
        val lost = ResetOnLoss(LostSecrets(secrets), reset = { resets++ })
        assertNull(lost.get("onboarding_step")) // unreadable: treated as gone, never thrown at the screens
        assertEquals(1, resets)
        val fresh = opener.get(lost)
        assertTrue(fresh.open)
        assertTrue(resets >= 1)
        assertArrayEquals(fresh.key, secrets.get(LocalDb.KEY)) // a new key, readable again
    }

    /** A store whose wrapping key is gone: every read throws until it is cleared. */
    private class LostSecrets(private val inner: MemorySecrets) : com.onelifestack.account.Secrets by inner {
        private var lost = true
        override fun get(name: String): ByteArray? {
            if (lost) throw com.onelifestack.account.SecretsLost()
            return inner.get(name)
        }
        override fun clear() {
            inner.clear()
            lost = false
        }
    }

    @Test fun theSameKeyKeepsTheSameDatabase() {
        val a = opener.get(secrets)
        assertSame(a, opener.get(secrets))
        assertArrayEquals(a.key, secrets.get(LocalDb.KEY))
    }

    @Test fun aClearedKeyAlsoReplacesTheOpenDatabase() {
        val old = opener.get(secrets)
        secrets.clear() // the key store was lost (a restore, say)
        assertNull(secrets.get(LocalDb.KEY))
        val fresh = opener.get(secrets) // the next process would find no key for the old file: so does this one
        assertNotSame(old, fresh)
        assertTrue(!old.open && fresh.open)
        assertArrayEquals(fresh.key, secrets.get(LocalDb.KEY))
        assertSame(fresh, opener.get(secrets))
    }

    @Test fun aWipeLeavesNeitherTheFileNorItsKey() {
        val db = opener.get(secrets)
        secrets.clear()
        opener.wipe()
        assertTrue(!db.open)
        assertNull(file)
        assertNull(secrets.get(LocalDb.KEY))
        val next = opener.get(secrets) // a new file under a new key
        assertTrue(!next.key.contentEquals(db.key))
        assertEquals(3, deletes) // each new key deletes whatever file was there, and the wipe deletes its own
    }
}
