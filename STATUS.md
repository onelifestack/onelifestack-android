# Status
Created from the pipeline template. docs/PLAN.md is still the empty template (owner approval pending).

## Plan 4, phase 1: contract package (branch feat/contract, 2026-12-01)
- `app/src/main/kotlin/com/onelifestack/android/contract/`: seal/unseal, data key, batches (Ed25519), presence,
  HLC, pairing (X25519, check code, commit, sealRoot/openRoot). X25519/Ed25519 come from **BouncyCastle 1.81 (new
  dependency)**, lightweight API only, no provider registered. A pure-Kotlin JSON writer matches `JSON.stringify`.
- Vectors: `app/src/test/resources/contract/v1.json`, byte-identical to onelifestack-app `contract/vectors/v1.json`
  at 8e48716f2a6a20fb5a756662dfcba69bbf317690 (head of `feature/screen-time-p1`; see SOURCE.md there).
- Passing: `./gradlew testDebugUnitTest` (31 tests: 10 vector, 20 rule, 1 template), `./gradlew check`,
  assembleRelease (R8), assembleDebugAndroidTest, and the gate's own Gradle command
  (`--no-build-cache --continue testDebugUnitTest lintDebug assembleDebug`). Commit emails meet the gate's rule.
- **Not run:**
  - `loop gate android`, `loop audit` and `loop lesson list` (this session had no permission to run them).
  - The device smoke pass.
  - Conformance rule 2: Kotlin output opening in the TypeScript reference.
  - The Kan card and the developer site were not updated.
- The R8 pass does not prove BouncyCastle survives shrinking yet: nothing references `contract/`, so R8 strips it.
  Check this again when the first caller lands.
- **Owner:** commit c055818 renames the allowlisted androidx.core receiver permission to the new applicationId (the
  build failed without it since d7f0088). It is not a new permission, but it edits the guarded list, so it needs
  your yes; it is a separate commit you can drop.

### Review (android-reviewer on d7f0088..36254b6)
| Finding | Label | Why / fix |
|---|---|---|
| Non-integer numbers reject a whole batch | rejected | The README says numbers are integers only. **Web side:** enforce it in `sealBatch`/`sealPresence`. |
| Unbounded JSON nesting can overflow the stack | accepted | Depth cap of 64 (JsonException); `Envelope.fromText` maps server text failures to cannot_open |
| Sealing accepts what every receiver rejects | accepted | `seal` refuses an unknown `t` or `state` and an unsafe `seq` |
| Pairing failures are untyped | accepted | `Pairing.shared` throws IllegalArgumentException for a bad or low-order key; the flow must abort on it |
| Unknown change keys dropped; raw seeds held in memory | rejected for now | Nothing re-seals received changes or stores keys yet. When keys are stored, wrap them with Keystore and keep them out of backups. |
