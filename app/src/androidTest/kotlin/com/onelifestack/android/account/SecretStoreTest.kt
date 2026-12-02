package com.onelifestack.android.account

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.util.concurrent.CountDownLatch

/** Uses a throwaway prefs file and Keystore alias, never the app's real `ols_secrets` file or key. */
@RunWith(AndroidJUnit4::class)
class SecretStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = "test_ols_secrets"
    private val alias = "test-ols-secrets"

    private fun store() = SecretStore(context, file, alias)

    @Before @After fun clean() {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        context.deleteSharedPreferences(file)
    }

    @Test fun roundTripsAndRemoves() {
        val root = ByteArray(16) { it.toByte() }
        store().put("root", root)
        assertArrayEquals(root, store().get("root"))
        store().remove("root")
        assertNull(store().get("root"))
    }

    @Test fun putAllWritesEveryValueToDiskBeforeReturning() {
        store().putAll(mapOf("root" to ByteArray(16) { 1 }, "token" to byteArrayOf(2)))
        val text = File(context.applicationInfo.dataDir, "shared_prefs/$file.xml").readText()
        assertTrue(text, "\"root\"" in text && "\"token\"" in text)
    }

    /**
     * Each round deletes the alias, so the threads race the first creation of the Keystore key. Repeated because
     * one round only catches a missing lock when the threads happen to overlap.
     */
    @Test fun parallelFirstWritesFromSeveralInstancesAllOpen() {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        repeat(20) { round ->
            ks.deleteEntry(alias)
            context.deleteSharedPreferences(file)
            val gate = CountDownLatch(1)
            val names = (0 until 4).map { "v$it" }
            val threads = names.map { name ->
                Thread { gate.await(); store().put(name, name.encodeToByteArray()) }.apply { start() }
            }
            gate.countDown()
            threads.forEach { it.join() }
            for (name in names) assertArrayEquals("round $round $name", name.encodeToByteArray(), store().get(name))
        }
    }

    @Test fun aBlobCopiedUnderAnotherNameDoesNotOpen() {
        store().put("a", byteArrayOf(1, 2, 3))
        val prefs = context.getSharedPreferences(file, Context.MODE_PRIVATE)
        prefs.edit().putString("b", prefs.getString("a", null)).commit()
        assertThrows(SecretsLost::class.java) { store().get("b") }
    }

    /** Review fix (d): a lost Keystore key is SecretsLost on read and write, and never a fresh key. */
    @Test fun aLostKeystoreKeyIsSecretsLostNotANewKey() {
        store().put("root", ByteArray(16) { 1 })
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        assertThrows(SecretsLost::class.java) { store().get("root") }
        assertThrows(SecretsLost::class.java) { store().put("token", byteArrayOf(1)) }
        assertTrue(!KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(alias))
        store().clear()
        assertNull(store().get("root"))
        store().put("root", byteArrayOf(2)) // after the wipe a new key is fine
        assertArrayEquals(byteArrayOf(2), store().get("root"))
    }
}
