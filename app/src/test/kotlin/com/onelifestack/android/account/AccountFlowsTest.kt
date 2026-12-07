package com.onelifestack.android.account

import com.onelifestack.core.contract.Rebind
import com.onelifestack.android.FakeServerApi
import com.onelifestack.core.contract.B64
import com.onelifestack.core.contract.DeviceKeys
import com.onelifestack.core.contract.RecoveryCode
import com.onelifestack.core.net.ApiError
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
    private val root = ByteArray(16) { (it * 7).toByte() }
    private val code = RecoveryCode.rootToCode(root)
    private fun flows(local: Long = 0) = AccountFlows(server, secrets, "Test phone", { local }, { root.copyOf() })

    // Phase 1b: the browser signs in (the account is made there if new); the flows take its token from there on.
    private suspend fun AccountFlows.signIn(email: String) = signedIn(server.mint(email).token)
    private suspend fun AccountFlows.createAccount(email: String) = freshForEmptyAccount(signIn(email))!!
    private suspend fun AccountFlows.signInAgain(email: String) = signedInAgain(server.mint(email).token)

    /**
     * PR #10 fix review 5: the token holder refreshed while the person was on the code screen (a new access token,
     * refresh token and expiry). Keeping the account never writes the older access token from the sign-in back over it.
     */
    @Test fun keepingTheAccountLeavesANewerRefreshedTokenAlone() = runTest {
        val f = flows()
        val a = server.addAccount("a@b.c")
        a.check = AccountCheck.seal(root)
        server.devices += FakeServerApi.Device("web-1", a.user.id, "", "", "web-session")
        val s = f.signIn("a@b.c") // the sign-in's token, as the code screen holds it
        val newer = server.mint("a@b.c").token // the holder refreshed meanwhile
        secrets.putAll(mapOf(
            Secrets.ACCESS to newer.encodeToByteArray(),
            Secrets.REFRESH to "r2".encodeToByteArray(),
            Secrets.ACCESS_UNTIL to "999".encodeToByteArray(),
        ))
        f.acceptCode(s, code)
        assertEquals(newer, secrets.getString(Secrets.ACCESS))
        assertEquals("r2", secrets.getString(Secrets.REFRESH))
        assertEquals("999", secrets.getString(Secrets.ACCESS_UNTIL))
    }

    @Test fun createAccountKeepsTheRootPendingThenRegistersAndWritesTheCheck() = runTest {
        val f = flows()
        val acc = f.createAccount("a@b.c")
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
        assertTrue(server.devices.isEmpty())
        var seedsAtRegister = false
        server.beforeRegister = { seedsAtRegister = secrets.values.containsKey(Secrets.SIGN_SEED) && secrets.values.containsKey(Secrets.ROOT) }
        assertEquals(CheckResult.WRITTEN, f.finish(acc))
        assertTrue("keys and root are on disk before POST /api/devices", seedsAtRegister)
        assertEquals(acc.token, secrets.getString(Secrets.TOKEN))
        assertEquals(server.devices.single().id, secrets.getString(Secrets.DEVICE_ID))
        assertTrue(AccountCheck.opens(root, ServerCheck.Blob(server.accounts["a@b.c"]!!.check!!)))
        assertNull(f.pendingAccount())
    }

    /** Review H1: leaving the code screen (or losing the process) must not lock the person out. */
    @Test fun aNewAccountLeftBeforeTheConfirmStepResumesWithTheSameCode() = runTest {
        flows().createAccount("a@b.c")
        val again = AccountFlows(server, secrets, "Test phone", { 0 }, { ByteArray(16) { 1 } }) // a new process
        val pending = again.pendingAccount()!!
        assertArrayEquals(root, pending.root)
        assertEquals(code, pending.code)
        assertEquals("u1", pending.user.id)
    }

    @Test fun anEmptyAccountSignedInByEmailGetsAFreshCodeInsteadOfAskingForIt() = runTest {
        server.addAccount("a@b.c") // e.g. a sign-up whose /token failed after /register
        val f = flows()
        val s = f.signIn("a@b.c")
        val fresh = f.freshForEmptyAccount(s)!!
        assertArrayEquals(root, fresh.root)
        assertEquals(CheckResult.WRITTEN, f.finish(fresh))

        val withDevice = flows().signIn("a@b.c")
        assertNull(flows().freshForEmptyAccount(withDevice))
    }

    /**
     * Device pass finding 1: an account first used in My Digital Well Being (web sign-ins and the wellbeing app
     * register keyless everyday devices, docs/API.md "Devices") has devices but no vault check. Keyless devices can't
     * hold a root, so they don't block: the main app makes the account's code as for an empty account, and claims it.
     */
    @Test fun keylessEverydayDevicesDontBlockAFreshCode() = runTest {
        val a = server.addAccount("a@b.c")
        server.devices += FakeServerApi.Device("wb-web-1", a.user.id, "", "", "wb-browser-1")
        server.devices += FakeServerApi.Device("wb-web-2", a.user.id, "", "", "wb-browser-2")
        val f = flows()
        val s = f.signIn("a@b.c")
        assertTrue(f.isEmpty(s))
        val fresh = f.freshForEmptyAccount(s)!!
        server.devices += FakeServerApi.Device("wb-app", a.user.id, "", "", "wb-phone") // another one meanwhile
        assertEquals(CheckResult.WRITTEN, f.finish(fresh))
        assertTrue(AccountCheck.opens(root, ServerCheck.Blob(a.check!!)))
    }

    /** The other side of finding 1: a device with keys may hold a root that never wrote the check, so it still blocks. */
    @Test fun aKeyedDeviceWithoutACheckStillBlocksAFreshCode() = runTest {
        val a = server.addAccount("a@b.c")
        server.devices += FakeServerApi.Device("wb-web", a.user.id, "", "", "wb-browser")
        server.devices += FakeServerApi.Device("web", a.user.id, "B", "S", "browser")
        val f = flows()
        val s = f.signIn("a@b.c")
        assertTrue(!f.isEmpty(s))
        assertNull(f.freshForEmptyAccount(s))
        assertTrue(secrets.values.isEmpty())
    }

    /** Review of #36: a device with only one key isn't keyless: it blocks a fresh code, at sign-in and at the claim. */
    @Test fun aDeviceWithOnlyOneKeyStillBlocks() = runTest {
        val a = server.addAccount("a@b.c")
        server.devices += FakeServerApi.Device("half", a.user.id, "B", "", "browser")
        val f = flows()
        assertNull(f.freshForEmptyAccount(f.signIn("a@b.c")))
        server.devices.clear()
        val fresh = f.freshForEmptyAccount(f.signIn("a@b.c"))!!
        server.devices += FakeServerApi.Device("half2", a.user.id, "", "S", "browser2")
        assertEquals(ACCOUNT_CHANGED, (runCatching { f.finish(fresh) }.exceptionOrNull() as FlowError).code)
        assertNull(a.check)
    }

    /** ... and one with keys that registers while the fresh code is on screen refuses the claim, as before. */
    @Test fun aKeyedDeviceAppearingNextToKeylessOnesStillRefusesTheClaim() = runTest {
        val a = server.addAccount("a@b.c")
        server.devices += FakeServerApi.Device("wb-web", a.user.id, "", "", "wb-browser")
        val f = flows()
        val fresh = f.freshForEmptyAccount(f.signIn("a@b.c"))!!
        server.devices += FakeServerApi.Device("web", a.user.id, "B", "S", "browser")
        assertEquals(ACCOUNT_CHANGED, (runCatching { f.finish(fresh) }.exceptionOrNull() as FlowError).code)
        assertNull(a.check)
    }

    /** Ruling 2 (phase 2c): an empty-account snapshot never lets a typed code in, stale or not. */
    @Test fun aCodeTypedOnAnEmptySnapshotIsRefusedEvenIfACheckAppearedMeanwhile() = runTest {
        val a = server.addAccount("a@b.c")
        val f = flows()
        val s = f.signIn("a@b.c")
        a.check = AccountCheck.seal(ByteArray(16) { 9 })
        val e = runCatching { f.acceptCode(s, code) }.exceptionOrNull()
        assertEquals("no_account_check", (e as FlowError).code)
        assertTrue(secrets.values.isEmpty())
        assertTrue(server.devices.isEmpty())
    }

    /** Second review H1: another device set the account up while this code was on screen. */
    @Test fun finishingAfterAnotherRootClaimedTheAccountWipesAndRegistersNothing() = runTest {
        val f = flows()
        val acc = f.createAccount("a@b.c")
        server.accounts["a@b.c"]!!.check = AccountCheck.seal(ByteArray(16) { 9 })
        val e = runCatching { f.finish(acc) }.exceptionOrNull()
        assertEquals(ACCOUNT_CHANGED, (e as FlowError).code)
        assertTrue(secrets.values.isEmpty())
        assertTrue(server.devices.isEmpty())
        assertEquals(listOf(acc.token), server.ended)
    }

    @Test fun finishingAfterAnotherDeviceRegisteredWithoutACheckIsRefusedToo() = runTest {
        val f = flows()
        val acc = f.createAccount("a@b.c")
        server.devices += FakeServerApi.Device("other", acc.user.id, "B", "S", "elsewhere")
        assertEquals(ACCOUNT_CHANGED, (runCatching { f.finish(acc) }.exceptionOrNull() as FlowError).code)
        assertNull(server.accounts["a@b.c"]!!.check)
    }

    @Test fun finishingAgainAfterAPartialRunIsFine() = runTest {
        val f = flows()
        val acc = f.createAccount("a@b.c")
        f.finish(acc)
        secrets.putAll(mapOf(Secrets.CODE_PENDING to byteArrayOf(1)))
        assertEquals(CheckResult.PRESENT, f.finish(acc)) // its own device and check don't count against it
        assertEquals(1, server.devices.size)
    }

    /** Second review M2: the empty-account snapshot is re-read for devices too, not only for the check. */
    @Test fun aFirstDeviceCodeIsRefusedWhenADeviceAppearedMeanwhile() = runTest {
        val a = server.addAccount("a@b.c")
        val f = flows()
        val s = f.signIn("a@b.c")
        server.devices += FakeServerApi.Device("other", a.user.id, "B", "S", "elsewhere")
        val e = runCatching { f.acceptCode(s, code) }.exceptionOrNull()
        assertEquals("no_account_check", (e as FlowError).code)
        assertTrue(secrets.values.isEmpty())
        assertEquals(0, server.putChecks)
    }

    /** Review M1: a check write that failed is done on the next start. */
    @Test fun resumeWritesAMissingCheckAndRegistersAMissingDevice() = runTest {
        val f = flows()
        val acc = f.createAccount("a@b.c")
        val offline = object : com.onelifestack.android.net.ServerApi by server {
            override suspend fun putCheck(token: String, check: String) = throw ApiError(0, "network", "offline")
        }
        runCatching { AccountFlows(offline, secrets, "Test phone").finish(acc) }
        assertNull(server.accounts["a@b.c"]!!.check)
        assertEquals(CheckResult.WRITTEN, f.resume(acc.token, acc.user.id))
        assertEquals(1, server.devices.size)
    }

    /** Review M3: another account's leftovers are wiped when a new one is kept, not mistaken for "unlinked". */
    @Test fun keepingAnotherAccountClearsTheOldDeviceInsteadOfCallingItUnlinked() = runTest {
        server.addAccount("a@b.c")
        val f = flows()
        f.finishFirst()
        secrets.remove(Secrets.TOKEN) // account A signed out, its device kept
        val acc = f.createAccount("b@b.c")
        f.finish(acc)
        assertEquals(acc.user.id, secrets.getString(Secrets.USER_ID))
        assertEquals(server.devices.last().id, secrets.getString(Secrets.DEVICE_ID))
        assertEquals(2, server.devices.size)
    }

    /** A join cut off right after collect (the token is minted once) is finished by the next start's resume. */
    @Test fun aPairingJoinCutOffBeforeMeIsFinishedOnTheNextStart() = runTest {
        val a = server.addAccount("a@b.c")
        server.sessions["paired"] = a.user.id
        val offline = object : com.onelifestack.android.net.ServerApi by server {
            override suspend fun me(token: String) = throw ApiError(0, "network", "offline")
        }
        runCatching { AccountFlows(offline, secrets, "p").joinedByPairing(root, "paired", "a@b.c") }
        assertEquals("paired", secrets.getString(Secrets.TOKEN))
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
        assertTrue(server.devices.isEmpty())

        val start = Session.start(secrets) as Session.Start.SignedIn // the next app start
        assertNull(start.account.userId)
        assertEquals(CheckResult.WRITTEN, flows().resume(start.account.token!!, start.account.userId))
        assertEquals("u1", secrets.getString(Secrets.USER_ID))
        assertEquals(server.devices.single().id, secrets.getString(Secrets.DEVICE_ID))
    }

    /** Ruling 2 (phase 2c), like the web: no check, no typed code, empty account included. A fresh code only. */
    @Test fun anEmptyAccountRefusesATypedCodeAndStoresNothing() = runTest {
        server.addAccount("a@b.c")
        val f = flows()
        val s = f.signIn("a@b.c")
        assertTrue(f.isEmpty(s))
        val e = runCatching { f.acceptCode(s, code) }.exceptionOrNull()
        assertEquals("no_account_check", (e as FlowError).code)
        assertTrue(secrets.values.isEmpty())
        assertEquals(0, server.putChecks)
        assertTrue(server.devices.isEmpty())
    }

    /** Review 3 (phase 2c): a new account whose code is not confirmed yet has no root to give away. */
    @Test fun noRootIsSharedWhileTheCodeIsPending() = runTest {
        val f = flows()
        val acc = f.createAccount("a@b.c")
        assertEquals("code_pending", (runCatching { f.rootToShare() }.exceptionOrNull() as FlowError).code)
        f.finish(acc)
        assertArrayEquals(root, f.rootToShare())
    }

    /** Review 3: signing in again with the code still unconfirmed registers nothing; the confirm step does that. */
    @Test fun signingInAgainWithAPendingCodeRegistersNoDevice() = runTest {
        val f = flows()
        f.createAccount("a@b.c")
        secrets.remove(Secrets.TOKEN) // a 401 before the confirm step
        f.signInAgain("a@b.c")
        assertTrue(server.devices.isEmpty())
        assertNotNull(f.pendingAccount())
    }

    /** Review 2 (phase 2c): a new pairing never wipes an account already on this phone. */
    @Test fun aPairingJoinRefusesToWipeAStoredAccount() = runTest {
        val a = server.addAccount("a@b.c")
        server.sessions["paired"] = a.user.id
        secrets.putAll(mapOf(Secrets.ROOT to ByteArray(16) { 3 }, Secrets.TOKEN to "old".encodeToByteArray()))
        val e = runCatching { flows().joinedByPairing(root, "paired", "a@b.c") }.exceptionOrNull()
        assertEquals("account_on_phone", (e as FlowError).code)
        assertArrayEquals(ByteArray(16) { 3 }, secrets.get(Secrets.ROOT))
        assertEquals("old", secrets.getString(Secrets.TOKEN))
        assertEquals(0, secrets.cleared)
    }

    /** Review fix (a), end to end: an account with devices but no check refuses a typed code and stores nothing. */
    @Test fun aCodeIsRefusedWhenTheAccountHasDevicesButNoCheck() = runTest {
        val a = server.addAccount("a@b.c")
        server.devices += FakeServerApi.Device("old", a.user.id, "B", "S", "elsewhere")
        val f = flows()
        val s = f.signIn("a@b.c")
        try {
            f.acceptCode(s, code)
            fail("accepted")
        } catch (e: FlowError) {
            assertEquals("no_account_check", e.code)
            assertEquals(CodeRule.NO_CHECK_TEXT, e.message)
        }
        assertTrue(secrets.values.isEmpty())
        assertEquals(0, server.putChecks)
    }

    @Test fun aVerifiedCodeIsKeptButNeverWritesTheCheck() = runTest {
        val a = server.addAccount("a@b.c")
        a.check = AccountCheck.seal(root)
        server.devices += FakeServerApi.Device("old", a.user.id, "B", "S", "elsewhere")
        val f = flows()
        // as read off a screen: lower case, lookalikes, line breaks
        f.acceptCode(f.signIn("a@b.c"), code.lowercase().replace("0", "o").replace("-", "\n"))
        assertEquals(0, server.putChecks)
        assertArrayEquals(root, secrets.get(Secrets.ROOT))
    }

    @Test fun anotherAccountsCodeIsBadCode() = runTest {
        server.addAccount("a@b.c").check = AccountCheck.seal(ByteArray(16) { 9 })
        val f = flows()
        val s = f.signIn("a@b.c")
        val e = runCatching { f.acceptCode(s, code) }.exceptionOrNull()
        assertEquals("bad_code", (e as FlowError).code)
        assertEquals("That code doesn't look right; check it and try again.", e.message)
        assertTrue(secrets.values.isEmpty())
    }

    /** A code that isn't one (a typo the check symbols catch) is refused before any call: the server sees nothing. */
    @Test fun aMistypedCodeMakesNoCall() = runTest {
        server.addAccount("a@b.c").check = AccountCheck.seal(root)
        val counting = com.onelifestack.android.CountingApi(server)
        val f = AccountFlows(counting.api, secrets, "Test phone", { 0 }, { root.copyOf() })
        val s = f.signIn("a@b.c")
        val before = counting.count
        assertTrue(before > 0) // the proxy does count
        val typo = code.dropLast(1) + (if (code.last() == 'X') 'Y' else 'X')
        for (bad in listOf(typo, code.dropLast(1), "", "abandon ".repeat(12))) {
            val e = runCatching { f.acceptCode(s, bad) }.exceptionOrNull()
            assertEquals(bad, "bad_code", (e as FlowError).code)
            assertEquals("That code doesn't look right; check it and try again.", e.message)
        }
        assertEquals("no call for a code that isn't one", before, counting.count)
        assertTrue(secrets.values.isEmpty())
    }

    @Test fun signingInAgainReBindsTheSameDeviceWithAnIncreasingServerTimeProof() = runTest {
        server.addAccount("a@b.c")
        val f = flows(local = 5)
        f.finishFirst()
        val deviceId = secrets.getString(Secrets.DEVICE_ID)!!
        secrets.remove(Secrets.TOKEN) // the sign-in ended (401)
        secrets.putAll(mapOf(Secrets.LAST_REBIND_AT to (server.now!! + 10).toString().encodeToByteArray()))
        f.signInAgain("a@b.c")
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
        val s = f.signIn("a@b.c")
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
        val e = runCatching { AccountFlows(broken, secrets, "p").signIn("a@b.c") }.exceptionOrNull()
        assertEquals("network", (e as ApiError).code)
        assertTrue(secrets.values.isEmpty()) // the controller ends the half-open sign-in (AppControllerTest)
    }

    @Test fun aSignInAgainWithAnotherAccountIsRefused() = runTest {
        server.addAccount("a@b.c")
        server.addAccount("b@b.c")
        val f = flows()
        f.finishFirst()
        secrets.remove(Secrets.TOKEN)
        val e = runCatching { f.signInAgain("b@b.c") }.exceptionOrNull()
        assertEquals("other_account", (e as FlowError).code)
        assertNull(secrets.getString(Secrets.TOKEN))
    }

    /** The first device of an empty account, the only way under ruling 2: a fresh code, confirmed, then finish. */
    /** Second review (side note to M1): a join cut off before `me` has no user id yet; the email still guards. */
    @Test fun signingInAgainBeforeTheUserIdIsKnownStillRefusesAnotherAccount() = runTest {
        server.addAccount("a@b.c")
        server.addAccount("b@b.c")
        secrets.putAll(mapOf(Secrets.ROOT to root, Secrets.EMAIL to "a@b.c".encodeToByteArray()))
        val e = runCatching { flows().signInAgain("b@b.c") }.exceptionOrNull()
        assertEquals("other_account", (e as FlowError).code)
        assertNull(secrets.getString(Secrets.TOKEN))
        flows().signInAgain("a@b.c") // the same account is fine
        assertEquals("u1", secrets.getString(Secrets.USER_ID))
    }

    private suspend fun AccountFlows.finishFirst() {
        finish(freshForEmptyAccount(signIn("a@b.c"))!!)
    }
}
