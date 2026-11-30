package com.onelifestack.android.account

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SecretStoreTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun roundTripsAndRemoves() {
        val s = SecretStore(context)
        val root = ByteArray(16) { it.toByte() }
        s.put("test_root", root)
        assertArrayEquals(root, SecretStore(context).get("test_root"))
        s.remove("test_root")
        assertNull(s.get("test_root"))
    }

    @Test fun putAllWritesEveryValueToDiskBeforeReturning() {
        SecretStore(context).putAll(mapOf("test_root" to ByteArray(16) { 1 }, "test_token" to byteArrayOf(2)))
        val file = java.io.File(context.applicationInfo.dataDir, "shared_prefs/${SecretStore.FILE}.xml").readText()
        assert("test_root" in file && "test_token" in file)
        SecretStore(context).remove("test_root")
        SecretStore(context).remove("test_token")
    }

    /** On a fresh install this also races the first creation of the Keystore key from two instances. */
    @Test fun parallelFirstWritesFromTwoInstancesBothOpen() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val threads = listOf("test_x", "test_y").map { name ->
            Thread { gate.await(); SecretStore(context).put(name, name.encodeToByteArray()) }.apply { start() }
        }
        gate.countDown()
        threads.forEach { it.join() }
        for (name in listOf("test_x", "test_y")) {
            assertArrayEquals(name.encodeToByteArray(), SecretStore(context).get(name))
            SecretStore(context).remove(name)
        }
    }

    @Test fun aBlobCopiedUnderAnotherNameDoesNotOpen() {
        val s = SecretStore(context)
        s.put("test_a", byteArrayOf(1, 2, 3))
        val prefs = context.getSharedPreferences("ols_secrets", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("test_b", prefs.getString("test_a", null)).commit()
        assertThrows(Exception::class.java) { s.get("test_b") }
        s.remove("test_a")
        s.remove("test_b")
    }
}
