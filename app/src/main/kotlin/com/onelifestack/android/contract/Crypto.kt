package com.onelifestack.android.contract

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The single error for anything that does not open: wrong key, changed byte, wrong AAD, bad shape. */
class CannotOpen : Exception("cannot_open")

/**
 * Runs [block]; any failure becomes [CannotOpen]. Only for opening, where the README requires a single failure mode.
 * Non-Exception throwables (for example a library linkage error) count too, except VM errors: out of memory or a
 * stack overflow is never reported as cannot_open. The instrumented vector test (sharedTest) expects the recorded
 * vectors to seal byte for byte and to open, so a library clash on a device fails it instead of hiding here.
 */
internal inline fun <T> openOrFail(block: () -> T): T =
    try {
        block()
    } catch (e: CannotOpen) {
        throw e
    } catch (e: VirtualMachineError) {
        throw e
    } catch (e: Throwable) {
        throw CannotOpen()
    }

/** Standard base64 with padding (java.util.Base64: on Android from API 26, and in JVM tests). */
object B64 {
    fun encode(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun decode(s: String): ByteArray = Base64.getDecoder().decode(s)
}

internal object Rand {
    private val random = SecureRandom()
    fun bytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }
}

/** HKDF-SHA-256 (RFC 5869). */
internal object Hkdf {
    fun sha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length in 1..255 * 32)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(length)
        var t = ByteArray(0)
        var done = 0
        var n = 1
        while (done < length) {
            mac.update(t)
            mac.update(info)
            mac.update(n.toByte())
            t = mac.doFinal()
            val take = minOf(t.size, length - done)
            t.copyInto(out, done, 0, take)
            done += take
            n++
        }
        return out
    }
}

/** AES-256-GCM key for everything sealed under the vault root. */
class DataKey private constructor(val key: SecretKey) {
    companion object {
        /** HKDF-SHA-256 of the 16-byte root, salt `onelifestack/data-key/v1`, info `aes-gcm-256`. */
        fun derive(root: ByteArray): DataKey {
            val k = Hkdf.sha256(root, "onelifestack/data-key/v1".encodeToByteArray(), "aes-gcm-256".encodeToByteArray(), 32)
            return DataKey(SecretKeySpec(k, "AES"))
        }
    }
}

/** `[0x01][12-byte IV][ciphertext + 16-byte tag]`, AES-256-GCM with the AAD as UTF-8. */
object Sealed {
    private const val VERSION: Byte = 1
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    /** [iv] is for the shared test vectors only: leave it out so each seal gets a fresh random IV. */
    fun seal(key: SecretKey, plain: ByteArray, aad: String, iv: ByteArray = Rand.bytes(IV_BYTES)): ByteArray {
        require(iv.size == IV_BYTES) { "bad_iv" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(aad.encodeToByteArray())
        return byteArrayOf(VERSION) + iv + cipher.doFinal(plain)
    }

    fun open(key: SecretKey, sealed: ByteArray, aad: String): ByteArray {
        if (sealed.size < 1 + IV_BYTES + TAG_BITS / 8 || sealed[0] != VERSION) throw CannotOpen()
        return openOrFail {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 1, IV_BYTES))
            cipher.updateAAD(aad.encodeToByteArray())
            cipher.doFinal(sealed, 1 + IV_BYTES, sealed.size - 1 - IV_BYTES)
        }
    }
}

/** Pure Ed25519 (RFC 8032) from BouncyCastle: the platform only has it from API 33. */
object Ed25519Sig {
    fun publicOf(seed: ByteArray): ByteArray = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    fun sign(seed: ByteArray, message: ByteArray): ByteArray {
        val s = Ed25519Signer()
        s.init(true, Ed25519PrivateKeyParameters(seed, 0))
        s.update(message, 0, message.size)
        return s.generateSignature()
    }

    /** False for a bad key or signature of any shape, never throws. */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean =
        try {
            if (publicKey.size != 32 || signature.size != 64) {
                false
            } else {
                val v = Ed25519Signer()
                v.init(false, Ed25519PublicKeyParameters(publicKey, 0))
                v.update(message, 0, message.size)
                v.verifySignature(signature)
            }
        } catch (e: Exception) {
            false
        }
}

/** RFC 8410 PKCS8 for a raw 32-byte X25519 or Ed25519 private key: a fixed 16-byte prefix, then the key. */
object Pkcs8 {
    val X25519 = prefix(0x6e)
    val ED25519 = prefix(0x70)

    private fun prefix(oid: Int) =
        byteArrayOf(0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, oid.toByte(), 0x04, 0x22, 0x04, 0x20)

    fun wrap(prefix: ByteArray, seed: ByteArray): ByteArray {
        require(seed.size == 32)
        return prefix + seed
    }

    fun unwrap(prefix: ByteArray, pkcs8: ByteArray): ByteArray {
        require(pkcs8.size == 48 && pkcs8.copyOf(16).contentEquals(prefix)) { "not an RFC 8410 PKCS8 key" }
        return pkcs8.copyOfRange(16, 48)
    }
}

/** A device's two key pairs: X25519 (pairing) and Ed25519 (batch signatures). Private halves are raw seeds. */
class DeviceKeys private constructor(
    val boxPriv: ByteArray,
    val boxPub: ByteArray,
    val signPriv: ByteArray,
    val signPub: ByteArray,
) {
    override fun toString() = "DeviceKeys(boxPub=${B64.encode(boxPub)}, signPub=${B64.encode(signPub)})"

    companion object {
        fun fromSeeds(boxSeed: ByteArray, signSeed: ByteArray): DeviceKeys {
            require(boxSeed.size == 32 && signSeed.size == 32)
            val boxPub = X25519PrivateKeyParameters(boxSeed, 0).generatePublicKey().encoded
            return DeviceKeys(boxSeed.copyOf(), boxPub, signSeed.copyOf(), Ed25519Sig.publicOf(signSeed))
        }

        /** Rebuild keys from their PKCS8 private halves (the public halves follow from them). */
        fun fromPkcs8(boxPriv: ByteArray, signPriv: ByteArray) =
            fromSeeds(Pkcs8.unwrap(Pkcs8.X25519, boxPriv), Pkcs8.unwrap(Pkcs8.ED25519, signPriv))

        fun generate() = fromSeeds(Rand.bytes(32), Rand.bytes(32))
    }
}
