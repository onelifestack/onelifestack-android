# Status
Created from the pipeline template. docs/PLAN.md is still the empty template (owner approval pending).

**Pipeline state: not done.** `loop gate android` has never run on this work (refused in both sessions), and there
has been no device smoke pass. Only the Gradle commands listed below have run.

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
