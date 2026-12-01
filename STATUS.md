# Status
Created from the pipeline template. docs/PLAN.md is still the empty template (owner approval pending).

**Pipeline state: not done.** `loop gate android` has never run on this work (refused again this session, as in the
three before), and there has been no device smoke pass and no emulator run. Only the Gradle commands listed below
have run.

## Waiting for the owner
- **Plan 4 phase 2b (branch feat/account-screens, 2026-12-01) needs your yes on these:**
  - **Permissions, in their own commit (368c756):** INTERNET (the app now syncs with the account's server; the
    owner's brief asked for it) and CAMERA (Devices → Scan a code, asked for only on that screen;
    `uses-feature camera.any required=false`, so phones without a camera type the code). You can drop the commit.
  - **New dependencies (e013736):** OkHttp 4.12.0, kotlinx-coroutines 1.10.2, core-splashscreen 1.0.1, CameraX
    1.5.1, ML Kit barcode-scanning 17.3.0 (bundled model), lifecycle-viewmodel/runtime-compose 2.9.4, and **ZXing
    core 3.5.3, which the brief did not name**: it draws the QR. Test-only: coroutines-test, org.json 20240303.
    The versions are the ones already in the local Gradle cache. This session's Gradle cannot reach Maven (TLS
    handshake refused, PKIX), so `--offline` is used. CameraX 1.5.1 asks for exifinterface 1.3.2, which isn't
    cached, so it is lifted to 1.4.1. okio is lifted to 3.16.0 and kotlin-stdlib-jdk8 to 2.2.10: OkHttp 4.12 asks
    for Kotlin 1.8/1.9 artifacts that aren't cached. All of this is in `constraints {}`.
  - **ML Kit telemetry: please decide.** The merged manifest now has Google's `datatransport` (the CCT/Firelog
    backend, `JobInfoSchedulerService`, `AlarmManagerSchedulerBroadcastReceiver`), which ML Kit uses to send usage
    logs to Google. CLAUDE.md says no analytics without you.
    - **Also unverified:** `ACCESS_NETWORK_STATE` stays removed. On Android 14+ a JobScheduler job with a network
      constraint may then throw on the first scan (a reviewer concern, not seen on a device).
    - **Options:**
      - decode with ZXing instead of ML Kit (no Play code, no telemetry; ZXing is already here for drawing);
      - keep ML Kit and allow `ACCESS_NETWORK_STATE`;
      - keep ML Kit and strip the datatransport components with `tools:node="remove"`. That needs a device test.
    
    I left ML Kit as briefed and changed neither.
  - **Debug server URL:** `https://homelab.tail38d2ad.ts.net:8445` is a `buildConfigField` for debug, as plan 4
    says. Release has `""` and every call answers "This build has no server set". A reviewer flagged that a
    personal hostname is now in the repo. Kept, because the plan names it.
- **Typed words on an empty account: please confirm.** Your brief lists the first device (no devices, no check) as
  a trusted root that writes the check, and the code does that. But the vendored `web-vault/accountCheck.ts`
  (lines 77, 91–94) says a typed-words root "may only ever match a check, never write the first one". The
  `rootTrust.ts` it imports isn't vendored, and the local web checkout doesn't have it.
  - **What the app does:** on an empty account, Enter words offers both typing words and "I don't have words yet:
    make new ones".
  - **Safeguard:** either way, the check and the device list are re-read just before the check is written.
  - **If the web's stricter reading is right,** drop the typed path for empty accounts (`WordsRule.FirstDevice`).
- **The vendored README is out of date on typed words.** The code follows your ruling R-P3-6 (`WordsRule`):
  - an account with devices but no check refuses the words ("Your words can't be checked yet. Use another device
    instead.");
  - the old test "accepted when no check" was replaced by the R-P3-6 tests.
  
  `AccountCheck.acceptsRoot` is now `AccountCheck.opens` and takes only a blob, so "no check" can't be mistaken
  for "accepted".
- **Contract question, still open:** README line 114 says the claimer "ignores any later ready"; line 116 says any
  nonce change aborts. The code aborts (`nonce_changed`), as the web's `claimPairing` does after the reveal.
- **Still open from phase 2:**
  - BouncyCastle 1.81 needs your OK.
  - Commit c055818 (allowlist rename) needs your yes.
  - docs/PLAN.md is still the empty template.

## Plan 4, phase 2b: HTTP layer, screens and review fixes (feat/account-screens, 2026-12-01)
**What is built (unit-tested on the JVM; no screen has been seen on a device):**
- `net/Http.kt`, `net/Api.kt`: OkHttp, cancelled with the coroutine, off the main thread.
  - **Bearer:** only on signed-in calls.
  - **`X-Pair-Secret`:** only on `ready` and the poll. Pairing create, ready and poll have no bearer.
  - **CSRF for `/register`:** `GET /auth/csrf`, then the header and the cookie. The browser-style session that
    `/register` opens is logged out, best effort. **Untested against the real server.**
  - **Errors:** problem details become `ApiError(status, code, message, retryAfter, fieldErrors)`. Bodyless 409/410
    on claim become `already_claimed`/`expired`, like the web. A network failure, including a drop mid-body, is
    status 0. A malformed reply is `bad_reply`.
  - **Server time:** `ServerClock` takes it from `Date` and carries it on `elapsedRealtime`.
  - **JSON:** org.json, lenient, so `User.settings` with floats is fine.
- `account/AccountFlows.kt`:
  - **Create account:** register → token → a fresh root, stored at once and marked `words_pending`. The quiz
    checks three words; then the account is claimed and the device registered.
    - **Claiming:** the check and devices are re-read; the check is written, or compared if present.
    - **If another device set the account up meanwhile,** the phone's copy is wiped and the person is sent to
      Welcome (`account_changed`).
  - **Sign in with email + words** (R-P3-6). An empty account can type words (first device) or get fresh ones. For
    a first device, the check and the device list are re-read and the check written before anything is kept.
  - **Sign in again:** after a 401 the root and device are kept, and the device is re-bound. `at` comes from server
    time, strictly above the last one sent, and is stored before the call.
  - **Unlinked device:** everything is wiped and the app returns to Welcome.
  - **`409 already_registered`:** adopted only when the current device's `boxPub` is ours.
  - **Account check:** written only for trusted roots: first device, pairing, or a new account.
  - **Resume:** every signed-in start finishes registration and the check.
- `pairing/PairingDrivers.kt`:
  - **New device:**
    - Shows a QR (`ols-pair:1:<id>:<code>:<b64url newPub>`) and an `XXXX-XXXX` code.
    - Rotates every 30 s with `replaces` until claimed, and rotates at once on a 410 before any claim.
    - Sends a single `ready` and resends the same nonce after a network blip.
    - Shows the digits and "Joining <email>", and collects only after confirm.
    - The token and root are stored before any other call (`me`) can fail.
  - **Claimer:**
    - Typed code, or scanned QR with `expectedNewPub` and `expectedId`.
    - A single reveal (`already_revealed` counts as sent).
    - The nonce is re-read after the reveal before the digits show.
    - Approve resends the same sealed root.
- **Screens** (`ui/`, Compose, functional; copy from the brief, because the canvas read was refused):
  - Splash: SplashScreen API, sprout, held until the stored sign-in is read.
  - Welcome: Create account · Sign in with another device · Sign in with email.
  - Create account: optional invite code. Then 12 words, then check 3.
  - Sign in with email, then the words.
  - Sign in again: with "Use another account".
  - Show code.
  - Home: a stub.
  - Devices: list, Scan a code (CameraX + ML Kit), Type a code. Then Check the numbers, then add.
  - Lost secrets: "sign in again".
  
  Throughout: FLAG_SECURE on the word screens, buttons ≥ 48 dp, every screen scrolls with IME padding, errors are
  live regions, and the theme is light or dark.
- **Review fixes for PR #6:**
  - **(a)** `WordsRule` (R-P3-6). Tests: devices with no check are refused; an empty account is accepted; verified
    words never write; bad words.
  - **(b)** A garbage `sealedRoot` gives `Aborted(root_cannot_open)` and null, never a throw. The new test was
    **green before any change**: `openRoot` already funnels every failure to `CannotOpen`, so the test pins the
    behaviour. The comment says so.
  - **(c)** `NewView.nonce` is the echo of `ready`. A different echo aborts with `nonce_changed`; an echo before
    ours was sent aborts with `nonce_before_ready`. All three new tests were red first.
  - **(d)** `SecretStore`:
    - KDoc: the key lives in the TEE where there is one, in software otherwise; no StrongBox.
    - A missing alias, or an unwrap failure (`GeneralSecurityException`), is `SecretsLost`. `get` never creates a
      key, and `putAll` creates one only while nothing is stored.
    - Keystore's `ProviderException` is not treated as lost: some are transient. Start shows "Try again" and
      wipes nothing. Which errors each maker's Keystore treats as permanent has not been checked on devices.
    - `Session.start` wipes the store and shows "Sign in again" (JVM test with an in-memory `Secrets`).
    - The instrumented `aLostKeystoreKeyIsSecretsLostNotANewKey` compiles; **it has never run**.
  - **(e)** `assets/bip39-english.txt` is copied from `onelifestack-app/apps/web/node_modules/@scure/bip39`
    (local checkout).
    - `WordList.english` pins it to the canonical SHA-256 `2f5eed53…dbda`, over the parsed words, so a CRLF
      checkout passes.
    - JVM tests: the web's own zero-root vector from `apps/web/src/vault/crypto.test.ts` ("abandon ×11 about"), and
      four Trezor BIP-39 vectors (7f…, 80…, ff…, 9e885d95…).

**Checks:**
- **Passing:** `./gradlew --offline --continue testDebugUnitTest lintDebug assembleDebug check assembleRelease
  assembleDebugAndroidTest` passes on the last code commit. It runs 142 JVM tests, 0 failures:
  - 29 pairing state machine;
  - 7 pairing drivers on a fake server with virtual time;
  - 21 account flows;
  - 12 HTTP;
  - 10 BIP-39;
  - 6 Back rules and error copy;
  - 4 words rule;
  - 4 session start;
  - 5 account check;
  - 3 rebind;
  - 40 contract;
  - 1 template.
  
  The plan's "instrumented test for the pairing state machine with a fake server" is **JVM-only** here: it uses
  the fake server and virtual time, not a device.
- **Test order:**
  - Only the (c) nonce tests were seen red before their fix.
  - (b) was green from the start.
  - The (a) words-rule tests and the review regression tests (H1, M1–M4, and the second review's H1 and M2) were
    written alongside their fixes and first ran green. They were never seen failing against the old code.
- **Not run:**
  - `../pipeline/bin/loop gate android` (approval refused).
  - `adb` and the emulator (refused), so none of the following ran:
    - the instrumented `SecretStoreTest` (now 5 tests);
    - the device contract vectors;
    - the vectors on a minified build. `contract/` now has release callers, and `assembleRelease` with R8
      succeeds, but nothing ran on it;
    - the device smoke pass;
    - the plan's walkthrough (create on the phone, pair a browser from the phone, pair the phone from a browser).
  - Nothing has talked to the homelab server.
  - Not checked: 360 dp, large font, dark mode and TalkBack.
  - `loop audit` and `loop lesson list`.
  - The Kan card and the developer site were not updated.
- **Not unit-tested:**
  - `AppModel`'s glue (an AndroidViewModel), the Compose screens and the scanner. They only compile and pass lint.
  - The Back rules and error copy were moved into `ui/Nav.kt` and are tested.
  - Untested: the double-tap guard on "make new ones" (second review H2) and the scanner's stop after a failed
    claim (M4).
- **First device check to run:** a QR scan on an API 34+ emulator, watching logcat for a datatransport
  `SecurityException` (ML Kit, see "Waiting for the owner").

### Second review (android-reviewer on c05539c..98bb809)
| Finding | Label | Why / fix |
|---|---|---|
| H1 finish ignores a MISMATCH; a stale pending root is kept after another device set the account up | accepted | `finish` claims the account (re-reads devices and check) before registering; else wipe + `account_changed` → Welcome. Tests |
| H2 double tap on "make new ones" can show one root and store another | accepted | Busy state; Back waits. Not tested (model glue) |
| M1 any ProviderException wipes everything | accepted | No longer SecretsLost; start shows Try again and wipes nothing |
| M2 first-device words use a stale device count | accepted | Device list re-read before the check is written. Test |
| M3 "Use another account" wipes in one tap; copy over-promises | accepted | Confirm step; copy names the 12 words for an only device |
| M4 a failed scan re-claims the same code in a loop | accepted | Scanner stops on an error until "Scan again". Not tested |
| L1 Cancel during approve can't undo it | accepted | "Stop waiting" and copy that says it may join anyway |
| L2 Back swallowed on screens the app starts on | accepted | `Nav.Back.Exit` for Welcome, Home, Sign in again, the pending words; tests |

### Phase 2b review (android-reviewer on b092aba..c05539c)
| Finding | Label | Why / fix |
|---|---|---|
| H1 leaving a new account before the quiz locks the person out | accepted | Root stored at once, marked `words_pending`, resumed on start; an empty account signed in by email gets fresh words; Back on the words stays. Tests |
| M1 a failed check write is never retried | accepted | `resume` on every signed-in start. Test |
| M2 MISMATCH ignored; first-device snapshot stale | accepted | First device writes/compares the check before keeping anything. Test |
| M3 Back from Sign in again leaves the old account, the next one is called unlinked | accepted | `keep` wipes another account's leftovers; Back stays on Sign in again, which has "Use another account". Test |
| M4 network drop mid-body / malformed reply / Keystore ProviderException crash | accepted | Body read inside the IOException catch; `bad_reply`; ProviderException → SecretsLost; a catch-all in the model. Tests for the first two |
| M5 ML Kit telemetry; possible Android 14 crash without ACCESS_NETWORK_STATE | open, for the owner | See "Waiting for the owner" |
| M6 the scanner dies after a foreign QR | accepted | `onCode` returns false to keep scanning. Not tested (device only) |
| M7 camera bound after leaving; no back camera crashes | accepted | Disposed flag before binding, front camera fallback, bind failures fall back to typing. Not tested |
| M8 Back during a busy step | accepted | Back waits while a step is talking to the server |
| M9 words in screenshots, Recents, keyboard learning | accepted | FLAG_SECURE on word screens; quiz fields are password type. Not checked on a device |
| L1 Keystore reads on the main thread | accepted | Email cached at start; token reads moved into the IO steps |
| L2 Back swallowed on Welcome | accepted | Back leaves the app on Welcome and Home |
| L3 keyboard covers buttons | accepted | `imePadding()` on every page. Not checked on a device |
| L4 copy: "other devices safe"; raw reason codes; 401 in pairing; no live region | accepted | Copy fixed; `PairingFailed.plain`; 401 → Sign in again; live-region errors |
| L5 a network drop on rotation ends pairing; polling in background | first accepted, second rejected for now | Rotation retries. Background polling stops with the process; a lifecycle-aware pause can come with phase 3's lifecycle work |
| L6 stale STATUS; hostname in repo | STATUS accepted, hostname rejected | This file; the hostname is plan 4's named setting |
| No AppModel test | accepted as a gap | Logic is kept in AccountFlows/drivers (tested); AppModel is glue. Listed under Not unit-tested |

## Plan 4, phase 2: account, pairing and registration (feat/account-pairing, merged as PR #6)
Pure Kotlin with tests: `AccountCheck`, `Rebind`, `Bip39`, `WordList`, `WordQuiz` (`account/Account.kt`),
`NewDevicePairing`, `ClaimerPairing` and `CodeRotation` (`pairing/PairingFlow.kt`), and `SecretStore`. Phase 2b
above builds on them.

### Phase 2 review (android-reviewer on 09db93e..3a5279c)
| Finding | Label | Why / fix |
|---|---|---|
| M1 `apply()` and separate root/token writes can lose the one-shot token | accepted | `commit()`, `putAll` in one edit; instrumented test reads the file (never run) |
| M2 Keystore key creation races across instances | accepted | Process-wide lock on key creation; the instrumented test deletes a throwaway alias and races two threads (never run) |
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
  - R8: at phase 1 nothing in release referenced `contract/`. Phase 2b now calls it from release code and
    `assembleRelease` passes, but the device vector test has not run on a minified build.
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
