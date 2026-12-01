# Screen-time contract v1

The sealed formats every OneLifeStack device (web, Android, desktop) shares. The server only ever sees ciphertext.
The TypeScript reference is `apps/web/src/platform/contract/`; **Kotlin and Rust implementations must pass
`vectors/v1.json`** byte for byte (the TypeScript test `contract.vectors.test.ts` is the model; regenerate with
`GEN_VECTORS=1`, only for a deliberate format change, and bump the version).

Conventions: binary fields are standard base64 with padding. Public keys are raw 32 bytes; private keys in the
vectors are PKCS8 (RFC 8410) base64. Integers in text are decimal. All text is UTF-8.

## Keys

| What | How |
|---|---|
| Root | 16 random bytes (the vault's root, see `docs/VAULT.md`) |
| Data key | HKDF-SHA-256 of the root, salt `onelifestack/data-key/v1`, info `aes-gcm-256` -> AES-256-GCM |
| Device keys | X25519 (`boxPub`/`boxPriv`, pairing) and Ed25519 (`signPub`/`signPriv`, batch signatures) |

## Sealed blob

`[0x01][12-byte IV][ciphertext + 16-byte GCM tag]`, AES-256-GCM, AAD = the UTF-8 string below. Any failure to
open (wrong key, changed byte, wrong AAD, short input, wrong version byte) is the typed error `cannot_open`.

| What | AAD |
|---|---|
| Batch | `batch:<from>:<seq>` |
| Presence | `presence:<from>` |
| Root during pairing | `pair-root` |

## Batch envelope

`{ "v": 1, "from": <device id>, "seq": <integer>, "sealed": <base64 sealed blob>, "sig": <base64> }`

- Plaintext of `sealed`: the UTF-8 bytes of the changes array serialised exactly as ECMAScript `JSON.stringify`
  (see "JSON rules" below).
- `Change = { t, id, hlc, body }`, `t` one of `usage_hour`, `session`, `app_meta`, `reminder`, `reminder_event`,
  `device_meta`, `settings`.
- `sig` = Ed25519 (64 bytes) over the UTF-8 string `"<from>|<seq>|<sealed>"` (the `sealed` base64 text as sent).
- Opening: verify `sig` with the sender's `signPub` first, then unseal with AAD `batch:<from>:<seq>`. Any failure,
  including malformed input or a decrypted array whose items lack a string `t` (one of the types above), `id` or
  `hlc`, is `cannot_open`. The receiver looks up `signPub` by `env.from` in the account's device list; it never takes
  the key from the envelope.

## JSON rules (byte for byte)

Everything sealed as JSON is ECMAScript `JSON.stringify` output with no indent: no whitespace anywhere; non-ASCII
characters written raw as UTF-8 (not `\u` escapes; a lone surrogate is escaped `\udXXX`); only `"` (`\"`), `\`
(`\\`) and control characters below U+0020 are escaped, as `\b \t \n \f \r` where those short forms exist and
otherwise `\u00XX` with lowercase hex; `/` is not escaped. Object keys appear in the order listed here (the
insertion order a producer builds them in). Numbers are integers only, written in plain decimal (no floats, no
exponent). `null` is allowed where stated. Optional keys that are absent are omitted, never `null`.

Key order: each change is `t, id, hlc, body`. The contract does not pin `body` shapes: the bodies in the v1 vectors
are illustrative. Screen-time record bodies are defined in `contract/RECORDS.md`; their key
order follows the same rules.

The vectors include a non-ASCII string with quote, backslash and control characters, and a `null`.

## Presence

`sealed` = base64 of the sealed blob (AAD `presence:<from>`) over the JSON
`{ "state": "active"|"idle", "inUseSince": <ms|null>, "lastInputAt": <ms>, "fired"?: <string> }`
(keys in that order, `fired` omitted when absent). Opening checks the shape: `state` is `active` or `idle`,
`inUseSince` a number or null, `lastInputAt` a number, `fired` absent or a string; anything else is `cannot_open`.
`fired`, when present, is `<reminderId>|<slot>` of the reminder the sender just showed (RECORDS.md).

## Hybrid logical clock

`"<ms, 13 digits zero padded>-<counter, 4 digits zero padded>-<deviceId>"`. `hlcNow(prev, deviceId, nowMs)`: if
`prev` is null or its ms < `nowMs`, use `nowMs` with counter 0; otherwise keep prev's ms and use prev's counter + 1;
if that counter would pass 9999, use prev's ms + 1 with counter 0.
Compare as plain strings.

## Pairing crypto

- `pairShared(myPriv, theirPub)`: X25519 secret, then HKDF-SHA-256 with salt `onelifestack/pair/v1`:
  info `aes-gcm-256` -> the 32-byte AES-256-GCM `key` (non-extractable); info `check-secret` -> 32 bytes `check`.
- Check code (6 digits shown on both devices): HKDF-SHA-256 with input = `check`, salt = the two raw X25519 public
  keys concatenated, the byte-wise smaller first, info = the UTF-8 bytes `check` followed by the 32-byte pairing
  nonce, output 4 bytes; read as a big-endian unsigned
  integer, mod 1,000,000, zero padded to 6 digits. Both sides get the same code.
- `sealRoot`: seal the 16 root bytes with `key`, AAD `pair-root`, base64. `openRoot` rejects anything that does not
  decrypt to exactly 16 bytes (`cannot_open`).
- `commitOf(pub)`: base64 of SHA-256 over the raw 32-byte X25519 public key.

### Order on the typed-code path (commit / reveal)

A relay in the middle could grind keys until the check digits match, so the claimer commits first:

1. The claimer generates its X25519 key and sends `commitOf(claimerPub)` when it claims the code (not the key).
2. The new device reads the commit (its poll, with its secret), makes a fresh 32-byte nonce (`newPairNonce`) and
   posts `ready` with it.
3. The claimer reads the nonce (`GET /api/pair/{id}/claimer`), then reveals `claimerPub`.
4. The new device checks `commitOf(claimerPub) == commit`; if not, it aborts. Only after that does it show digits.
5. Both devices compute the check code over (both public keys, shared secret, nonce) and show it; the person
   confirms they match, then the root is sent with `sealRoot`.

Why: each side's last contribution arrives after the other side is bound. The claimer's key is fixed by the commit
before the nonce exists, and the nonce is fixed by the new device before the key is revealed. A relay in the middle
therefore cannot try keys or nonces until the digits match: it would have to choose its fake key before it knows the
nonce, and the nonce is only chosen after that choice is committed.

On the wire (`docs/API.md` "Pairing"): the pairing id is in the QR, so **the id alone is not a capability**. Creating
a pairing also returns a random 32-byte `secret` that stays on the new device (never in the QR or the typed code; the
server keeps only its SHA-256); the new device sends it as `X-Pair-Secret` when it posts `ready` and when it polls
`GET /api/pair/{id}`. The claimer reads the commit-phase state and the nonce through `GET /api/pair/{id}/claimer`
(signed in, the claiming device only). Approving stores only the sealed root; the app token is minted when the new
device collects it, once.

One-shot rules (the server is untrusted, so the clients enforce them):

- The nonce is base64 on the wire (32 raw bytes inside).
- The claimer reveals `claimerPub` exactly once. It fixes `newPub` from the claim response and the nonce from the
  first `ready` it sees; it ignores any later `ready`.
- The new device accepts a single commit and a single reveal, and sends a single `ready`.
- Any change to `newPub`, the commit, the nonce or `claimerPub` after it was first seen aborts the pairing; the
  person starts again with a new code.
- The claimer is protected because its key stays hidden behind the commit until the relay is bound, that is, until
  `newPub` and the nonce are both fixed; by then the relay can no longer pick a fake key to suit them.
- Confirm before collect (ruling R-P1-9): the new device shows the 6 digits **and** "Joining <email>" (the poll's
  `accountEmail`, there once the pairing is claimed) and collects the root and token (polls for the approval) only
  after the person confirms both. Cancel drops the one-time keys (`forgetPairing`). Someone who only saw the QR can
  then not pull the new device into their own account unnoticed.

The QR path does not depend on the commit (the new device's public key came out of band, in the QR), but it uses the
same flow.

## Device re-bind

A device is registered against one sign-in. When that sign-in ends, the device signs in again and proves it holds its
long-term Ed25519 key: `sig` = Ed25519(`signPriv`, UTF-8 `ols-rebind|<userId>|<deviceId>|<at>`), base64, with `at`
the current time in ms as a decimal integer. The server verifies it with the stored `signPub`, accepts `at` within 5
minutes of its clock and only above the last accepted one, and keeps the device's id, keys and mailbox
(`docs/API.md` "Devices"; TypeScript `rebindProof` in `apps/web/src/platform/devices.ts`).

## Recovery code

The root as a person writes it down (it replaced the 12 words on 2026-12-01). Alphabet (Crockford base32)
`0123456789ABCDEFGHJKMNPQRSTVWXYZ`. The 16-byte root, read big-endian as a 130-bit number whose top 2 bits are zero,
gives 26 symbols, most significant first; then 2 check symbols, the first 10 bits of SHA-256(root). The 28 symbols are
shown as 7 groups of 4 joined by `-`. Reading one back: ignore case, spaces, hyphens and line breaks; read `O` as `0`
and `I`/`L` as `1`; anything else (including `U`), a length other than 28, a first symbol above `7` (top bits set) or a
wrong check is the typed error `bad_code`, before any server or vault call. A recovery file
(`OneLifeStack recovery code <last group>.txt`, at most 16 KB) is read by taking the first run of 28 code symbols whose check
passes; its groups may be split by up to 3 separator characters (dashes, spaces, dots, line breaks), and a run that
isn't a code is skipped. `vectors/v1.json` `recoveryCode.valid` (root hex and code, both ways) and `recoveryCode.invalid` (inputs that
must be `bad_code`) pin it for every implementation.

## Account check

Every account has at most one check blob on the server (`GET`/`PUT /api/account/vault-check`, `docs/API.md`):
`check` = the sealed blob (§ Sealed blob) of the UTF-8 text `ols-account-ok` under the account's data key, AAD
`account-check`, base64. The first device whose vault is open writes it when `GET` says there is none (a `PUT` that
gets 409 `exists` lost a race and leaves it alone); the server never replaces it. Every device that opens a vault from
a typed or uploaded recovery code (web, Android, desktop) must first derive the data key from it and, when a check
exists, refuse the code (`bad_code`) unless the check opens to exactly that text, writing nothing. When none exists and
the account already has devices, the code is refused too (`no_account_check`: "Your code can't be checked yet. Use
another device instead."), so a foreign code can never become a device's root or the account's first check
(ruling R-P3-6). Only a device whose root is trusted writes the check: the account's first device (no devices and no
check yet), a device that received the root by pairing (it came from a device of the account), or a device whose
recovery code was verified against an existing check. TypeScript: `apps/web/src/vault/accountCheck.ts` and
`apps/web/src/vault/rootTrust.ts`.

## Vectors (`vectors/v1.json`)

Fixed root, two devices (PKCS8 private keys), fixed IVs (the `iv` fields), one batch, one presence, one pairing
(nonce, check code, sealed root, commit), two HLC cases, and `mustFail` cases (each has a `kind`: `batch`, `presence` or
`root`) that must be rejected with `cannot_open`: flipped byte, flipped byte re-signed by the sender (reaches the AEAD),
wrong `from`, wrong signer key, presence opened with the wrong `from`, sealed root opened with the wrong shared key. An implementation passes when it reproduces every sealed/sig/code
value from the inputs and rejects every `mustFail` case.

### Conformance

1. Every implementation OPENS the v1 vectors (batch, presence, root) and gets the same parsed values (structural
   JSON equality, not byte equality of the plaintext).
2. Every implementation's own sealed output opens in the TypeScript reference.
3. Byte-for-byte reproduction of `sealed` and `sig` is required only when sealing the vectors' exact change objects
   with the fixed IV and keys (hence the JSON rules above).
