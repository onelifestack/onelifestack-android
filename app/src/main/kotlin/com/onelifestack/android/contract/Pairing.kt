package com.onelifestack.android.contract

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import java.security.MessageDigest
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/** Pairing crypto (contract/README.md, "Pairing crypto"). The commit / reveal order is the caller's job. */
object Pairing {
    /** `key` seals the root; `check` only feeds [checkCode]. */
    class Paired(val key: SecretKey, val check: ByteArray)

    private val SALT = "onelifestack/pair/v1".encodeToByteArray()

    /**
     * X25519 (BouncyCastle: the platform only has it from API 31), then HKDF-SHA-256 into `key` and `check`.
     * `theirPub` comes through the untrusted relay: a wrong length or a low-order key (all-zero secret) throws
     * IllegalArgumentException, and the pairing flow must abort on it.
     */
    fun shared(myPriv: ByteArray, theirPub: ByteArray): Paired {
        require(myPriv.size == 32 && theirPub.size == 32) { "bad_key" }
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(myPriv, 0))
        val secret = ByteArray(agreement.agreementSize)
        try {
            agreement.calculateAgreement(X25519PublicKeyParameters(theirPub, 0), secret, 0)
        } catch (e: IllegalStateException) { // BouncyCastle refuses an all-zero shared secret
            throw IllegalArgumentException("bad_key", e)
        }
        val key = Hkdf.sha256(secret, SALT, "aes-gcm-256".encodeToByteArray(), 32)
        val check = Hkdf.sha256(secret, SALT, "check-secret".encodeToByteArray(), 32)
        secret.fill(0)
        return Paired(SecretKeySpec(key, "AES"), check)
    }

    /** Base64 SHA-256 of a raw X25519 public key: what the claimer sends before revealing its key. */
    fun commitOf(pub: ByteArray): String = B64.encode(MessageDigest.getInstance("SHA-256").digest(pub))

    /** The fresh 32-byte nonce the new device sends with `ready`. */
    fun newNonce(): ByteArray = Rand.bytes(32)

    /** Byte-wise compare as unsigned, like the TypeScript Uint8Array compare. */
    fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (d != 0) return d
        }
        return a.size - b.size
    }

    /**
     * The 6 digits both devices show: HKDF-SHA-256(ikm = `check`, salt = lower public key || higher public key,
     * info = "check" || 32-byte nonce) -> 4 bytes, big-endian unsigned, mod 1,000,000, zero padded.
     */
    fun checkCode(myPub: ByteArray, theirPub: ByteArray, check: ByteArray, nonce: ByteArray): String {
        require(nonce.size == 32) { "bad_nonce" }
        val (lo, hi) = if (compareUnsigned(myPub, theirPub) <= 0) myPub to theirPub else theirPub to myPub
        val b = Hkdf.sha256(check, lo + hi, "check".encodeToByteArray() + nonce, 4)
        val n = ((b[0].toLong() and 0xff) shl 24) or ((b[1].toLong() and 0xff) shl 16) or
            ((b[2].toLong() and 0xff) shl 8) or (b[3].toLong() and 0xff)
        return (n % 1_000_000).toString().padStart(6, '0')
    }

    fun sealRoot(shared: SecretKey, root: ByteArray, iv: IvSource = Rand::bytes): String =
        B64.encode(Sealed.seal(shared, root, "pair-root", iv(12)))

    /** Rejects anything that does not decrypt to exactly 16 bytes. */
    fun openRoot(shared: SecretKey, sealed: String): ByteArray = openOrFail {
        Sealed.open(shared, B64.decode(sealed), "pair-root").also { if (it.size != 16) throw CannotOpen() }
    }
}
