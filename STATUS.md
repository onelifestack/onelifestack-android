# Status
Created from the pipeline template. docs/PLAN.md is still the empty template (owner approval pending).

## Plan 4, phase 1: contract package (branch feat/contract, 2026-12-01)
- `app/src/main/kotlin/com/onelifestack/android/contract/`: seal/unseal, data key, batches (Ed25519), presence,
  HLC, pairing (X25519, check code, commit, sealRoot/openRoot). X25519/Ed25519 from BouncyCastle 1.81 (lightweight
  API, no provider). Own JSON writer matching `JSON.stringify`.
- Vectors: `app/src/test/resources/contract/v1.json`, byte-identical to onelifestack-app `contract/vectors/v1.json`
  at 8e48716f2a6a20fb5a756662dfcba69bbf317690 (see SOURCE.md there).
- `./gradlew testDebugUnitTest` passes (31 tests); lintDebug, assembleDebug, assembleRelease (R8) and
  assembleDebugAndroidTest pass.
- Not run: `loop gate android` (it needed a permission this session did not have), the device smoke pass, and
  conformance rule 2 (Kotlin output opening in the TypeScript reference).
- Open for the owner: commit c055818 renames the allowlisted androidx.core receiver permission to the new
  applicationId (the build failed without it since d7f0088). Not a new permission.
- Open for the web side: the contract says numbers are integers only, and Kotlin rejects any batch holding a
  non-integer. The TypeScript seal does not enforce this yet.
- Later: once keys are stored, wrap the private seeds with Keystore and keep them out of backups.
