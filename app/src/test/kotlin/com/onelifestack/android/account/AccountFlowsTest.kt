package com.onelifestack.android.account

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.contract.B64
import com.onelifestack.android.contract.DeviceKeys
import com.onelifestack.android.net.ApiError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AccountFlowsTest {
    private val server = FakeServerApi()
    private val secrets = MemorySecrets()
    private val english = WordList.english(java.io.File("src/main/assets/bip39-english.txt").readText())
    private val root = ByteArray(16) { (it * 7).toByte() }
    private fun flows(local: Long = 0) = AccountFlows(server, secrets, "Test phone", { local }, { root.copyOf() })

    @Test fun createAccountStoresNothingUntilTheWordsAreCheckedThenRegistersAndWritesTheCheck() = runTest {
        val f = flows()
        val acc = f.createAccount("a@b.c", "pw", "A", null)
        assertTrue(secrets.values.isEmpty())
        var seedsAtRegister = false
        server.beforeRegister = { seedsAtRegister = secrets.values.containsKey(Secrets.SIGN_SEED) && secrets.values.containsKey(Secrets.ROOT) }
        assertEquals(CheckResult.WRITTEN, f.finish(acc))
        assertTrue("keys and root are on disk before POST /api/devices", seedsAtRegister)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
        assertEquals(acc.token, secrets.getString(Secrets.TOKEN))
        assertEquals(server.devices.single().id, secrets.getString(Secrets.DEVICE_ID))
        assertTrue(AccountCheck.opens(root, ServerCheck.Blob(server.accounts["a@b.c"]!!.check!!)))
    }

    /** Review fix (a), end to end: an account with devices but no check refuses typed words and stores nothing. */
    @Test fun wordsAreRefusedWhenTheAccountHasDevicesButNoCheck() = runTest {
        val a = server.addAccount("a@b.c")
        server.devices += FakeServerApi.Device("old", a.user.id, "B", "S", "elsewhere")
        val f = flows()
        val s = f.signIn("a@b.c", "pw")
        try {
            f.acceptWords(s, english.toWords(root).joinToString(" "), english)
            fail("accepted")
        } catch (e: FlowError) {
            assertEquals("no_account_check", e.code)
            assertEquals("Your words can't be checked yet. Use another device instead.", e.message)
        }
        assertTrue(secrets.values.isEmpty())
        assertEquals(0, server.putChecks)
        f.abandon(s)
        assertEquals(listOf(s.reply.token), server.ended)
    }

    @Test fun theFirstDeviceOfAnEmptyAccountKeepsTheWordsAndWritesTheCheck() = runTest {
        server.addAccount("a@b.c")
        val f = flows()
        val result = f.acceptWords(f.signIn("a@b.c", "pw"), english.toWords(root).joinToString(" "), english)
        assertEquals(CheckResult.WRITTEN, result)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
    }

    @Test fun verifiedWordsAreKeptButNeverWriteTheCheck() = runTest {
        val a = server.addAccount("a@b.c")
        a.check = AccountCheck.seal(root)
        server.devices += FakeServerApi.Device("old", a.user.id, "B", "S", "elsewhere")
        val f = flows()
        assertNull(f.acceptWords(f.signIn("a@b.c", "pw"), english.toWords(root).joinToString("\n"), english))
        assertEquals(0, server.putChecks)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
    }

    @Test fun anotherAccountsWordsAreBadWords() = runTest {
        server.addAccount("a@b.c").check = AccountCheck.seal(ByteArray(16) { 9 })
        val f = flows()
        val s = f.signIn("a@b.c", "pw")
        val e = runCatching { f.acceptWords(s, english.toWords(root).joinToString(" "), english) }.exceptionOrNull()
        assertEquals("bad_words", (e as FlowError).code)
        val typo = runCatching { f.acceptWords(s, "abandon ".repeat(12), english) }.exceptionOrNull()
        assertEquals("bad_words", (typo as FlowError).code)
        assertTrue(secrets.values.isEmpty())
    }

    @Test fun signingInAgainReBindsTheSameDeviceWithAnIncreasingServerTimeProof() = runTest {
        server.addAccount("a@b.c")
        val f = flows(local = 5)
        f.finishFirst()
        val deviceId = secrets.getString(Secrets.DEVICE_ID)!!
        secrets.remove(Secrets.TOKEN) // the sign-in ended (401)
        secrets.putAll(mapOf(Secrets.LAST_REBIND_AT to (server.now!! + 10).toString().encodeToByteArray()))
        f.signInAgain("a@b.c", "pw")
        val proof = server.rebinds.single()
        assertEquals(deviceId, proof.deviceId)
        assertEquals(server.now!! + 11, proof.at) // above the last one even though the server clock says less
        val keys = StoredAccount.load(secrets)!!.keys!!
        assertEquals(Rebind.proof(keys.signPriv, "u1", deviceId, proof.at), proof.sig)
        assertEquals(1, server.devices.size)
        assertNotNull(secrets.getString(Secrets.TOKEN))
    }

    @Test fun anUnlinkedDeviceWipesThePhone() = runTest {
        server.addAccount("a@b.c")
        val f = flows()
        f.finishFirst()
        server.devices.clear()
        val t = secrets.getString(Secrets.TOKEN)!!
        val e = runCatching { f.ensureRegistered(t, "u1") }.exceptionOrNull()
        assertEquals("unlinked", (e as FlowError).code)
        assertTrue(secrets.values.isEmpty())
    }

    @Test fun aRegistrationCutOffAfterTheServerKeptItIsAdoptedOnlyWithOurKeys() = runTest {
        server.addAccount("a@b.c")
        val f = flows()
        val s = f.signIn("a@b.c", "pw")
        val keys = DeviceKeys.generate()
        secrets.putAll(mapOf(Secrets.BOX_SEED to keys.boxPriv, Secrets.SIGN_SEED to keys.signPriv))
        server.devices += FakeServerApi.Device("kept", "u1", B64.encode(keys.boxPub), B64.encode(keys.signPub), s.reply.token)
        assertEquals("kept", f.ensureRegistered(s.reply.token, "u1"))

        secrets.clear()
        val other = flows()
        val e = runCatching { other.ensureRegistered(s.reply.token, "u1") }.exceptionOrNull()
        assertEquals("device_mismatch", (e as FlowError).code)
    }

    @Test fun aFailedDeviceListAtSignInIsAnErrorNotAnEmptyAccount() = runTest {
        server.addAccount("a@b.c")
        val broken = object : com.onelifestack.android.net.ServerApi by server {
            override suspend fun listDevices(token: String) = throw ApiError(0, "network", "offline")
        }
        val e = runCatching { AccountFlows(broken, secrets, "p").signIn("a@b.c", "pw") }.exceptionOrNull()
        assertEquals("network", (e as ApiError).code)
        assertEquals(1, server.ended.size) // the half-open sign-in was ended
    }

    @Test fun aSignInAgainWithAnotherAccountIsRefused() = runTest {
        server.addAccount("a@b.c")
        server.addAccount("b@b.c")
        val f = flows()
        f.finishFirst()
        secrets.remove(Secrets.TOKEN)
        val e = runCatching { f.signInAgain("b@b.c", "pw") }.exceptionOrNull()
        assertEquals("other_account", (e as FlowError).code)
        assertNull(secrets.getString(Secrets.TOKEN))
    }

    private suspend fun AccountFlows.finishFirst() {
        acceptWords(signIn("a@b.c", "pw"), english.toWords(root).joinToString(" "), english)
    }
}
