package com.onelifestack.android.data

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.Secrets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review follow-up 4 (PR #13): the local database never stays open under a key the secrets no longer hold. */
class KeyedOpenerTest {
    /** A database file on "disk": the key it was made with, and whether it is open. */
    class FakeDb(val key: ByteArray) { var open = true }

    private val secrets = MemorySecrets()
    private var file: ByteArray? = null // the key the file on disk was made with
    private var deletes = 0
    private var n = 0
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
    )

    @Test fun theSameKeyKeepsTheSameDatabase() {
        val a = opener.get(secrets)
        assertSame(a, opener.get(secrets))
        assertArrayEquals(a.key, secrets.get(LocalDb.KEY))
    }

    @Test fun aJoinThatClearsLeftoverSecretsAlsoReplacesTheOpenDatabase() = runBlocking {
        val old = opener.get(secrets) // a phone with a database but no account (an old device id, say)
        secrets.putAll(mapOf(Secrets.DEVICE_ID to "old".encodeToByteArray()))
        val server = FakeServerApi()
        val owner = server.addAccount("owner@x.y")
        server.sessions["tok"] = owner.user.id
        AccountFlows(server, secrets, "p", { 0 }, { ByteArray(16) }).joinedByPairing(ByteArray(16) { 1 }, "tok", "owner@x.y")
        assertNull("the join cleared the key", secrets.get(LocalDb.KEY))
        val fresh = opener.get(secrets) // the next process would find no key for the old file: so does this one
        assertNotSame(old, fresh)
        assertTrue(!old.open && fresh.open)
        assertArrayEquals(fresh.key, secrets.get(LocalDb.KEY))
        assertSame(fresh, opener.get(secrets))
    }

    @Test fun anUnlinkLeavesNeitherTheFileNorItsKey() {
        val db = opener.get(secrets)
        secrets.clear() // the account left this phone
        opener.wipe()
        assertTrue(!db.open)
        assertNull(file)
        assertNull(secrets.get(LocalDb.KEY))
        val next = opener.get(secrets) // the next account: a new file under a new key
        assertTrue(!next.key.contentEquals(db.key))
        assertEquals(3, deletes) // each new key deletes whatever file was there, and the wipe deletes its own
    }
}
