# Status
Created from the pipeline template. docs/PLAN.md is still the empty template (owner approval pending).

**Pipeline state: not done.** `loop gate android` has never run on this work (refused in all three sessions), and
there has been no device smoke pass. Only the Gradle commands listed below have run.

## Waiting for the owner
- **Plan 4 phase 2 is blocked on sources (branch feat/account-pairing, 2026-12-01).** This session could not read
  onelifestack-app: `gh api` was refused, and nothing outside this worktree can be read. Please vendor these files
  at `3f55c1d3` into `app/src/test/resources/` the way phase 1 vendored `contract/`, or allow `gh api` for the next
  session:
  - `docs/API.md` (Devices, Pairing, Relay, Account vault check, `/api/auth/register`, `/api/auth/token`)
  - `apps/web/src/platform/pairing.ts`, `apps/web/src/platform/devices.ts`
  - `apps/web/src/vault/accountCheck.ts`, plus whatever the web uses to turn the root into words (with
    `@scure/bip39`'s English word list) and one web-generated root → words vector
  - `docs/superpowers/plans/2026-11-30-p4-android.md`, and spec §5.2, §5.7 and §5.11 of
    `docs/superpowers/specs/2026-11-30-screen-time-platform-design.md`
  
  Without them, the wire shapes (JSON field names, status values, QR and typed-code formats, the register and token
  bodies) would be guesses. So the HTTP adapter, sign-up and sign-in, device registration and every screen that
  calls the server are **not written**.
- **BouncyCastle 1.81 (`org.bouncycastle:bcprov-jdk18on`) is a new dependency** and needs your OK. It supplies
  X25519/Ed25519, which the platform only has from API 31/33 (minSdk 26). Only the lightweight API is used, and no JCA
  provider is registered.
- **Commit c055818** (allowlist) renames the allowlisted androidx.core receiver permission to the new applicationId.
  The build has failed without it since d7f0088. It is not a new permission, but it edits the guarded list, so it
  needs your yes. It is a separate commit you can drop.

## Plan 4, phase 2: account, pairing and registration (feat/account-pairing): partial, not done
What is built covers only what the vendored contract README fully specifies. All of it is pure Kotlin with tests
written first, plus one Android class. **Nothing is called from the app yet. There are no screens. The app makes no
network calls (INTERNET stays removed), and no permission or dependency was added.**
- `account/Account.kt`:
  - `AccountCheck`: seal `ols-account-ok` (AAD `account-check`) and `acceptsRoot(root, ServerCheck)`. The check
    takes `ServerCheck.None` or `ServerCheck.Blob` rather than a nullable string, so a failed GET cannot pass as
    "no check".
  - `Rebind.proof` and `Rebind.serverTimeMs` (from the HTTP `Date` header).
  - `Bip39` index packing and checksum.
  - `WordList`, which checks only the shape of a list: 2048 words, sorted, unique.
  - `WordQuiz`, which checks three of the words.
- `pairing/PairingFlow.kt`: `NewDevicePairing` and `ClaimerPairing` are state machines with no I/O. They take typed
  views and enforce every one-shot rule:
  - single commit, single ready, single reveal;
  - the commit must match the revealed key;
  - `newPub` is pinned to the QR and the claim;
  - the nonce is pinned;
  - the email is pinned; with no email there are no digits;
  - the root is collected only after confirm;
  - cancel forgets the keys.
  
  `CodeRotation` sets the 30 s cadence.
- `account/SecretStore.kt`:
  - An AES-GCM Keystore key wraps the values, which are stored in private SharedPreferences.
  - Writes are synchronous. `putAll` saves the root and the token in one write.
  - The key is created under a process-wide lock.
  - `ols_secrets.xml` is excluded from backup and device transfer.
- **Contract question for the owner:** README line 114 says the claimer "ignores any later ready", but line 116
  says any change to the nonce aborts. The code aborts (`nonce_changed`), the stricter reading. Please confirm,
  and tell the web side.

**Not built (blocked on the sources above, or on your OK):**
- HTTP adapter, register and token, device registration (`POST /api/devices`), re-bind call, vault-check GET/PUT:
  wire shapes unknown, and INTERNET needs your OK (CLAUDE.md "No network ... without the owner").
- The English word list asset and the web-generated words vector: neither is in the repo. A list typed from memory
  could silently give a different root.
- Screens (splash, Welcome, Create account, Sign in with email, show code / scan / type code, digits, words):
  - Every screen past Welcome needs the adapter.
  - Splash needs `androidx.core:core-splashscreen`.
  - The scanner needs CameraX, ML Kit and the CAMERA permission.
  - Showing a QR needs an encoder. The task names no encoder library.
  
  Each of these is a dependency or permission for you to approve.
- The R8 keep check for `contract/` (phase 1 note) is still not due: release code does not call it yet.

**Checks:**
- **Passing:** `./gradlew --continue testDebugUnitTest lintDebug assembleDebug check assembleRelease
  assembleDebugAndroidTest` passes. It runs 82 JVM tests, 41 of them new: 25 pairing, 6 account check, 7 BIP-39,
  3 rebind. The instrumented `SecretStoreTest` compiles but has never run.
- **Not run:**
  - `../pipeline/bin/loop gate android` (approval refused).
  - `adb` and the emulator (refused), and so the instrumented `SecretStoreTest`.
  - The device smoke pass.
  - The emulator walkthrough.
  - The Kan card and the developer site were not updated.

### Phase 2 review (android-reviewer on 09db93e..3a5279c)
| Finding | Label | Why / fix |
|---|---|---|
| M1 `apply()` and separate root/token writes can lose the one-shot token | accepted | `commit()`, `putAll` in one edit; instrumented test reads the file (never run) |
| M2 Keystore key creation races across instances | accepted | Process-wide `@Synchronized` key(); the instrumented test deletes a throwaway alias and races two threads (never run) |
| M3 backup rules only exclude `root` | accepted | Explicit `sharedpref` exclude for `ols_secrets.xml` in both sections; not checked on a device |
| L1 cancel overwrites Done/Approved/Aborted | accepted | Cancel changes state only while live; test |
| L2 approve accepts a non-16-byte root | accepted | `require(16)`; test |
| L3 collect reply after an abort throws | accepted | Returns null when already ended; test |
| L4 `null` check conflates "none" with a failed GET | accepted | `ServerCheck` sealed type |
| Claimer `bad_key` untested | accepted | Test added |
| Ready/reveal retry unspecified; not thread-safe; wall-clock rotation | accepted (docs) | KDoc: driver resends the kept action (and the kept sealed root after approve), single thread, monotonic clock, cancel replaced pairings |
| `serverTimeMs` has 1 s resolution; `at` must increase | accepted (docs) | KDoc: use it as a clock offset, not as `at` |
| Nonce rule contradiction | open, for the owner | See above |
| BIP-39 comment slip | accepted | Fixed |

### Review of the phase 2 fixes (android-reviewer on 3a5279c..1a57502)
| Finding | Label | Why / fix |
|---|---|---|
| A failed `commit()` leaves the in-memory prefs changed | accepted (docs) | KDoc: the promise is about the disk; treat the exception as fatal for the flow |
| One-round race test rarely catches a missing lock | accepted | 20 rounds × 4 threads, alias deleted each round (never run) |
| A late second collect reply after Done throws | accepted | Returns null; test |
| KDoc line break | accepted | Fixed |

## Plan 4, phase 1: contract package
- `app/src/main/kotlin/com/onelifestack/android/contract/` has seal/unseal, the data key, batches (Ed25519),
  presence, HLC and pairing (X25519, check code, commit, sealRoot/openRoot). A pure-Kotlin JSON writer matches
  `JSON.stringify`. No UI yet.
- Vendored contract files are in `app/src/test/resources/contract/` (`v1.json`, `README.md`, `RECORDS.md`). They
  are byte-identical to onelifestack-app `3f55c1d30fb9ec95ae1a0483237cb5ee3ee36ec9` (head of
  `feature/screen-time-web`); SOURCE.md has the git blob ids. `v1.json` is unchanged from the earlier 8e48716f copy.

### Review fixes (branch fix/contract-review, 2026-12-01)
- **HIGH, settings type:** `Change.TYPES` now has the README's seven types, including `settings`. A test parses
  the vendored README list and checks it against the set. A settings change (shaped per RECORDS.md) seals and opens.
- **MEDIUM, BouncyCastle on old Android:**
  - `ContractVectorsTest` moved to `app/src/sharedTest/`. It now runs as a JVM test and is compiled into the
    instrumented test APK. The reviewer saw `v1.json` in the androidTest Java resources; I did not list the APK
    myself (`unzip` was refused). Method names were renamed without spaces, because DEX below API 30 rejects spaces.
  - `assembleDebugAndroidTest` builds, but the test has **not run on any emulator** (see below). No clash has been
    seen, so BouncyCastle is not relocated.
  - `openOrFail` now maps any Throwable to cannot_open, except `VirtualMachineError` (OOM and stack overflow pass
    through).
  - R8: nothing in release references `contract/` yet, so R8 strips it and no keep/dontwarn rules are needed.
    `assembleRelease` passes. Check again when the first caller lands, and run the device vector test on a
    minified build then.
- **LOW:**
  - `Hlc.parse` accepts only ASCII digits plus the `-` separators; a malformed `prev` counts as no prev.
  - The JSON `\u` escape accepts only four ASCII hex digits. Before, fullwidth and Arabic-Indic digits passed.
  - Presence matches the TypeScript `openPresence`: unknown keys are ignored and shape errors are rejected. This
    was already true; it is now pinned by tests.
- **Tests:**
  - `seq` = ±(2^53−1) round-trips through text.
  - `ContractReviewTest` prints a deterministic Kotlin-sealed envelope and presence (root, signPub, envelope,
    changes) as one `KOTLIN_SEALED_FIXTURE {...}` line in the test output
    (`app/build/test-results/testDebugUnitTest/TEST-...ContractReviewTest.xml`), for the homelab to open in TS.
- **Passing:**
  - `./gradlew --no-build-cache --continue testDebugUnitTest lintDebug assembleDebug check assembleRelease
    assembleDebugAndroidTest` passes. It covers 41 JVM tests: 10 vector, 10 review, 20 rule, 1 template.
  - The vendored files' `git hash-object` equals `git rev-parse 3f55c1d3...:contract/...`.
- **Not run:**
  - `../pipeline/bin/loop gate android` (refused by this session's permissions), `loop audit` and
    `loop lesson list`.
  - The instrumented vector test on the emulator, at the lowest API image and at the newest: `emulator` and `adb`
    were refused, and `winemu` is not on PATH here. This is still needed to close the MEDIUM item.
  - The device smoke pass.
  - Conformance rule 2: the printed fixture has not yet been opened by the TypeScript reference.
  - The Kan card and the developer site were not updated.

### Review of the fixes (android-reviewer on the fix/contract-review diff)
| Finding | Label | Why / fix |
|---|---|---|
| Staged index held only the old test's deletion | accepted | A sandbox refusal on `git add`; everything was staged together before the commit |
| Throwable→cannot_open could hide a BouncyCastle clash | rejected (asked for by the review brief) | The device vector test asserts that opening the recorded batch, presence and root **succeeds**, and that `verify` returns true, so a clash fails it loudly. The minified-build gap is noted above |
| HLC/presence "match TS" not verified | presence rejected, HLC rejected | Checked against `envelope.ts` at 3f55c1d3: `openPresence` ignores extra keys. TS `Number()` would accept `+`/space in a malformed prev; Kotlin ignores such a prev instead, as the brief asked. A prev is only ever our own output. **Web side:** consider a strict parse |
| Fixture settings body did not follow RECORDS.md | accepted | It now uses id `settings` and the `{field: {v, h}}` field map |
| Pinned commit is on a feature branch; no blob-hash test | rejected for now | SOURCE.md records the blob ids. A raw-bytes hash test would break on a CRLF checkout (`core.autocrlf`, no .gitattributes). Re-vendor from `develop` once it merges |
| Build comment claimed old Android ships org.bouncycastle | accepted | The comment now says what the test checks |

### Phase 1 review (android-reviewer on d7f0088..36254b6)
| Finding | Label | Why / fix |
|---|---|---|
| Non-integer numbers reject a whole batch | rejected | The README says numbers are integers only. **Web side:** enforce it in `sealBatch`/`sealPresence`. |
| Unbounded JSON nesting can overflow the stack | accepted | Depth cap of 64 (JsonException); `Envelope.fromText` maps server text failures to cannot_open |
| Sealing accepts what every receiver rejects | accepted | `seal` refuses an unknown `t` or `state` and an unsafe `seq` |
| Pairing failures are untyped | accepted | `Pairing.shared` throws IllegalArgumentException for a bad or low-order key; the flow must abort on it |
| Unknown change keys dropped; raw seeds held in memory | rejected for now | Nothing re-seals received changes or stores keys yet. When keys are stored, wrap them with Keystore and keep them out of backups. |
