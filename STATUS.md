# Status

## My Digital Wellbeing on Android TV (2026-12-28): built, waiting for a check on a real TV
**State:** the TV version is in the same app (PR #58) and in the 1.0.0 (10000) bundle, but Play shows it as "not
compatible" on a TV, because Android TV is not among the app's Form factors in Play Console yet. The owner postponed
the check on a real TV; nothing about TV is uploaded or in review.

**Done 2026-12-28** (PR #69 into `release/wellbeing-1.0`, PR #70 back into `develop`, CI green on both):
- Store pictures: 5 screenshots and the banner in `docs/store/screenshots/tv/`, drawn by `StoreScreenshotsTest`.
- The home-row banner says "My Digital Wellbeing" (it had the old spelling), and a TV says "Turned on 3 times", not
  "3 pickups". Both reach users with 1.0.1; 1.0.0 and the website beta 8 still have the old ones.
- Unit tests and lint pass. These changes were not run on a TV emulator or a real TV.

**Next, in order:**
1. Check on a real TV (owner present, Wireless debugging): Usage Access can be turned on (some TVs hide it, and without
   it the app can't count), about 10 minutes of viewing matches the count, then an overnight check.
2. If it passes: a line in the store listing that a TV has no sign-in, sync or reminders yet, and build 1.0.1.
3. The owner adds Android TV under Form factors, uploads the TV pictures and sends it for Google's TV review.
4. Later: sign-in on a TV with a code entered on the phone (not built).

## Google Play: My Digital Wellbeing 1.0.0 (10000), started 2026-12-20
| Value | |
|---|---|
| Package | `com.onelifestack.wellbeing` |
| Version | 1.0.0 (10000); the website betas are 0.1.0 (100), signed with another key, and can't update to it |
| App signing key on Play | the OneLifeStack suite key (the account permission needs it); public SHA-256 in `docs/signing-fingerprint.txt` |
| Upload | `./gradlew :wellbeing:bundleRelease`, then `scripts/sign-wellbeing-bundle.sh` (the owner types the password) |
| Store text, forms, pictures | `docs/store/LISTING.md`, `docs/store/screenshots/`, `docs/store/release-notes/` |
| Release branch | `release/wellbeing-1.0` (cut from `develop`; never deleted) |

**Added for Play:** Settings > About has the privacy policy and, signed in, "Delete your account" (the accounts page).
**Done 2026-12-20:** merged to `develop`, release branch cut, bundle 10000 built and signed, app created in Play Console
with the suite key. Play had put another app's upload key on it, so a reset is under way (check the fingerprint first).
Store listing, pictures and every App content form are filled in ("Need attention" is empty), including sign-in
details for Google's reviewer. Data safety (7 data types, all collected and optional, none shared) was checked against
Play's own CSV export. The content rating is the lowest everywhere: right while the app only links to Family on the
web; redo it if family screens are ever built into the app. Closed testing (Alpha) has its tester group and feedback
address.
**Done 2026-12-22 and 23:** 10000 uploaded to Internal testing and checked on a real phone (counting, reminders, sign-in
and sync pass), then published to closed testing (Alpha) on 23 Dec. Testers were invited on 24 Dec.
**Next:** at least 12 testers opted in for 14 days (count on the Play Console Dashboard), then apply for production.
For 1.0.1: on day one the app says "more than usual" with no history to compare with. From 1.0.1 the pipeline builds, signs and uploads on demand (`loop ship wellbeing`).
**Later versions:** version and notes in a PR to `release/wellbeing-1.0`, which must be merged back into `develop`.
Created from the pipeline template. docs/PLAN.md is still the empty template (owner approval pending).

## Shared :core and :account for Pocketful (feature/shared-core-for-pocketful, from develop bbea77e, 2026-12-18)
`Hlc` moved to its own file; `Change.fromJson(v, types = TYPES)` takes the type set (Wellbeing's default is unchanged); the vendored `pocketful-v1.json` test vectors are copied from a not yet merged contract commit (see `core/src/test/resources/contract/SOURCE.md`: re-sync after that merges). `:account` reads the account email from the ID token at sign-in (`Tokens.email`, display only; trimmed, 254 chars max, never a crash). Both modules are copied byte-identical into onelifestack-ui (`scripts/check-android-copy.sh` there checks the drift): change here first, then copy. Tests: `:core` 87, `:account` 92, `:wellbeing` 495 (1 skipped), `:app` 514 (1 skipped), lint green. PR open, not merged.

## Resume here (2026-12-08)
**MVP state:** all My Digital Wellbeing and main-app code for the MVP is merged into `develop` (385a578). The device passes (#25) pass on the homelab emulator and the OnePlus 7T (table below). Phase 2b (#13, #15, #19, #23, #25) is closed. Nothing is on `main` or Play yet.

**Waiting on the owner (decide or do):**
1. The handover screen's "Sync with your account" switch starts ON. Should it start off (to keep sync optional)? (#40 item 1)
2. Should the recovery-code field mask the code, with a show toggle? (#40 item 15)
3. Approve the copy: "You're signed out on this phone. Sign in again to turn sync on." / "Nothing counted today yet. Time on this phone shows here as you use it."
4. `~/keys/ols-snapshot-test-account.txt`: its email doesn't match the snapshot test user 24a14778. Fix the file, so later passes can unlink with the API instead of SQL.
5. Launch: domains and DNS, the `main` and VPS deploy, developer-site PR #2 wording, Play promo text, the Play closed test, publishing the marketing site.

**Next for Claude (no owner needed):** #40 fixed on fix/issue-40 (PR open, items 1 and 15 wait for the owner; section below). Then #39, #37, #35, #34. One PR per group, review, then merge into `develop`.

**How to re-run a device pass:**
- Homelab emulator: `~/bin/homeemu start` (emulator-5554, IST, tailnet DNS), and `homeemu stop` after.
- Debug builds point at the snapshot through `~/.gradle/gradle.properties`.
- The 7T is reached over USB on the test laptop.
  - It reaches the snapshot only with Tailscale on: `am broadcast -a com.tailscale.ipn.CONNECT_VPN -n com.tailscale.ipn/.IPNReceiver` (DISCONNECT_VPN after).
  - Sign-in opens the browser, so the owner does that step (we never read other apps' screens on owner phones).
- Grant Usage Access with `appops set <pkg> GET_USAGE_STATS allow`, not through Settings.
- The recovery code sits only in the controller's scratchpad. Never commit it.

## AccountClient: a failed holder answer is "can't reach" (fix/account-client-holder-failure, from develop 9d07642, 2026-12-08)
A RuntimeException from the main app (its own refusal or failure) on state, accessToken (other than its "network" and
"unlinked" answers), signOut or unlinked now lets the binding go and throws `IOException("holder_unreachable")`, as a
dead binder does; the state last heard stays (it was published as SignedOut). listen/state at bind were already a miss.
Wellbeing handles it as it does unreachable (offline round; Settings "not known"; the runner's forget catches it).

## AccountClient binding fixes (fix/account-client-binding, PR #45, from develop 3d83acf, 2026-12-08; closes #44)
From the reviews of the app ports; onelifestack-native-ui's `:account` copies `account/` byte for byte.
- `OwnSignIn` for good only for a main app signed with another key (#44; API 28+ `hasSigningCertificate` both ways,
  so a rotated key still matches; else `checkSignatures`; the decision is unit-tested, the platform call only on a
  device). Not installed / too old: `OwnSignIn`, looked at again after 30 s, so an install while the app runs is found.
  But for 10 min (`UPDATE_GRACE_MS`) after a bound main app was let go, "gone" is taken as an update: a miss
  (offline, the state last heard kept); after that, as uninstalled (own sign-in, re-checked every 30 s).
- A timeout, null or refused binding, or a dead binder is still `Holder`: the calls throw
  `IOException("holder_unreachable")` (as offline, never signed out or a null token); the next bind waits 2 s,
  doubling to 60 s, and a success starts over. Never this app's own sign-in in its place.
- Every binder call runs on `Dispatchers.IO`. Releases are atomic with the bind (one lock): a disconnect, a dead
  binding, a timeout, a cancelled caller or `close()` unbinds (after bindService returns, if it was still running);
  `close()` ends a pending bind at once, without a miss or backoff. Bound with `BIND_AUTO_CREATE |
  BIND_WAIVE_PRIORITY | BIND_NOT_FOREGROUND` (My Routines review). One-shot readers call `close()`; screens watching
  `state` call `state()` on resume (pushes made while the main app was dead aren't replayed).
- Wellbeing: while the main app doesn't answer, Settings' account is "not known" (`AccountView.signedIn == null`):
  `Everyday.ACCOUNT_UNKNOWN`, "Open OneLifeStack" and the on-phone delete (no own Sign in, no switch, no signed-out
  copy), read again on start and on resume (keeping its note/error, never while a delete or sync ask is open); Home's
  card keeps "Turn sync on". "Open OneLifeStack" with the main app gone says so (`MAIN_APP_MISSING`), never a dead
  button. A sync round fails as offline (no stale own token sent, nothing erased); the unlinked mark stays.
- **Owner note (by design):** a main app that is installed and signed with our key but never answers (broken) leaves
  every borrowing app "offline" (no sync, no sign-in offered) until it is updated or uninstalled. Never a second sign-in.
- No emulator or adb run.

## #40 small findings (fix/issue-40, from develop 8016079, 2026-12-08)
One commit per item or small group, test first (red seen, then green). No emulator or adb; the controller re-runs the
device check. Items 1 (handover sync switch default) and 15 (masking the recovery code) wait for the owner: untouched.
- **3** (952061e): at the join, the pre-join `device_meta` takes the account's name before anything is queued.
- **5** (085002f): Delete everything and the on-phone delete call `erased` too (as the unlinked erase did); the app
  clears this app's reminder notifications (`ReminderNotifier.cancelAll`, tag `reminder`) and re-arms.
- **12** (718d796): `Session.Start.SignInAgain.unlinked` (the stored `device_unlinked` reason, only told); the main
  app's Sign in again says the phone was removed (no "keeps its data": signing in again adds it back as new).
- **13** (e15d08a): not reproduced. The onboarding step is in the secrets, which no delete touches; the 7T's
  "Pick some reminders" (w40, 08:35 IST) came 7 h after the on-phone delete, right after the main-app fresh-install
  run, with Usage Access pre-granted and Back shown: most likely a reinstall. Guard test kept.
- **14, 17** (90e2a41): "Keep it" was there, below "Delete it all" and past the screen's bottom (7T dump w49); the two
  now sit side by side (FlowRow). The Delete everything ask names every device on the account.
- **6, 11** (e40497c): signed out, the handover card leaves out the sync-gap, "until you turn sync on" and privacy
  copy; title, sign-in line and Sign in stay (`AppController.syncOfferText`).
- **2, 4, 7, 8, 9, 16** (120bf24): Home's total uses this phone's own count (`Today`, whole minutes) for its part, so
  it agrees with "Today on this phone"; 0m devices left out; next reminder "in about N hours" / "tomorrow at" / "on
  Thursday at"; "Good evening" until 05:00; no "than usual" without an earlier counted day (`Insights.usualSoFar`);
  "1 pickup"; "Sign in to OneLifeStack…"; longest stretch capped at the total (Home, Screen time, Today); today's chart
  before 06:00 starts at the bar of now.
- **10**: checked, no change. With no account there is no Home card by design: onboarding has no sync step, sync is
  off until turned on in Settings → Sync & data after its privacy copy (`Onboarding` doc, `Everyday.PRIVACY`, #15); the
  Home card is only the main-app handover card.
- **Left (for the owner):** the synced `usage_hour` rows start on UTC hours, so in a half-hour zone (IST) the hour
  that straddles midnight counts on the earlier day in Screen time (web parity rule, untouched); and the app in front
  reaches the hours only once its session closes. Home no longer shows it; Screen time's chart still can.
- **PR #43 review fixes:** (I1) the main app carries "unlinked" through every Sign in again rebuild (cancel, another
  account, busy) and `signedOut()` reads `Secrets.UNLINKED`; (I2) the main app's own round answered 401
  `device_unlinked` calls `TokenHolder.signOutUnlinked(refusedBearer)`, so the reason is kept; (I3) Home adds this
  phone's count only when its day is Home's date. Minors: the 90-minute rule comes before "tomorrow"; the usual
  averages only the earlier days with time; Home's dots keep Screen time's colour per device (`colorOrder`); no double
  `checkSoon` after a delete (`erased` does it); `CancelAllTest` (Robolectric) shows only tag `reminder` is cleared.
  Copy: the unlinked Sign in again now warns that signing in again clears this phone and needs the recovery code.
- **PR #43 re-review fixes (95c9676, 230a21d):** "removed" is durable: the main app keeps `Session.REMOVED`, set
  whenever the holder's `UNLINKED` is seen, cleared only by signing back in to the account (or the wipe), so another
  account's discard, a restart or a late plain 401 no longer lose it; `signedOut()` keeps a reason already known.
  The plain Sign in again line is now neutral ("Your sign-in for {email} ended. Sign in again in your browser.").
  Every "usual" averages the earlier days with time: `vsUsual` uses `usualSoFar`, the apps list's 7-day trend divides
  by the earlier days with time (two old InsightsTest expectations changed; this departs from the web's /7). Left at
  /7: the missing-device hatch estimate; the main app's own Insights (not in scope).
- **PR #43 re-review 3:** the wipe (`accountGone`) resets the in-memory "removed", so a fresh account in the same
  process isn't told it was removed; `Session.start` with a token held drops a stale `REMOVED`. Known gap (rare):
  `REMOVED` is written only when `Session.removed()` runs, so if another app's sign-in clears the holder's
  `UNLINKED` before this app reads it, the reason is lost here (closing that needs a holder-side change).
- **New copy for the owner:** see the PR body.
- **Unit tests (after the re-review fixes, via olsgradle):** `:wellbeing` 424 (1 skipped), `:app` 500 (1 skipped), `:account` 61, `:core` 84 (untouched), 0 failed. **Lint:** `:wellbeing:lintDebug :app:lintDebug` pass. Not run: `loop gate`, emulator/adb, assemble.

## Device passes, #25 (develop cf76557, 2026-12-08): ALL PASS
Both apps were debug builds from develop cf76557, against the homelab snapshot (:8445 API, :8447 accounts), with the test account. The evidence is in the controller's session scratchpad (devpass4/e5554, devpass4/7t). Screens were read only while our apps were in front.

| Step | Homelab emulator (Android 16 / API 36, IST) | OnePlus 7T (OxygenOS, Android 12, IST) |
| --- | --- | --- |
| Fresh install of both apps | PASS | PASS |
| Onboarding, starters skipped | PASS | PASS (Usage Access granted with appops) |
| Reminder at a clock slot: `dumpsys alarm` shows the right IST hour, and it fires | PASS (07:30 / 00:53) | PASS (01:20) |
| Exactly one notification with both apps installed | PASS | PASS |
| Main app sign-in (browser, then recovery code, then device name) | PASS | PASS (the owner did the browser step) |
| Handover import into wellbeing | PASS | PASS |
| Sync on; device and rows on the snapshot server | PASS | PASS (usage_hour, session, settings, device_meta, app_meta) |
| Delete everything (server and phone) | PASS | PASS; the local-only delete passed too |
| Unlink (server unlink, `end_reason=device_unlinked`) | PASS: erase, notice, card "Sign in" | PASS: erase, notice, card "Sign in" |
| Main app after the unlink | PASS: "Sign in again", data kept | PASS: "Sign in again", data kept |

Not run: 360 dp / font 2.0 / TalkBack on the 7T (it would mean changing the owner's display settings), and the web Settings → devices unlink button. The unlink ran as the server's own SQL (`DeviceService.remove` plus `SessionStore`), because the stored test credentials don't match the account. The findings, none blocking, are in #40 (handover sync switch on by default, contradictory card after an unlink, the chart starts at 06:00, the totals disagree, the greeting at night, notifications kept after an erase, the Delete everything dialog's cancel button, the recovery code shown unmasked) and in #39 (PR #38 review minors).

## Unlink device run findings (fix/unlink-signed-out, from develop 0939d61, 2026-12-07)
Five findings of the latest device run, one commit each, test first. No emulator or adb here; the controller re-runs
the device check.
1. **FAIL: signed out after an unlink** (b422835). The main app (holder) learns of an unlink only on its own next call,
   so wellbeing's card still offered "Turn sync on" and a tap said "check your connection". Design: wellbeing keeps its
   own mark (`UnlinkedSignIn`: a SHA-256 of the refused token in its secrets, never the token) and is signed out while
   the mark stands, whatever the account's state says. The mark goes when the account says signed out, hands out another
   token (signed in again, either app) or a sign-in finishes here. It also tells the main app over the existing account
   service: new `IAccount.unlinked(token)` (appended last, so an older holder ignores it), and the holder drops that
   session (`TokenHolder.signOutUnlinked(token)`: its tokens go and the `UNLINKED` flag is set) only while the token is
   still its own (a late report never ends a newer sign-in). The main app's shared sign-in ends there: bound apps hear
   signed out, and the main app asks to sign in again on its next start (root, device and keys kept). The main app
   erases nothing on a report: nothing in app/src/main reads the flag (`UnlinkedReportTest` pins this). A card turn-on answered
   `device_unlinked` turns the card to Sign in (no note; `HANDOVER_SIGN_IN` on the card), never `SYNC_FAILED`. The
   Handover provider's `SYNC` was not used: it carries sync on/off, not the sign-in. Tests: `UnlinkedSignInTest`
   (incl. the round's erase then the card offers Sign in with the account still signed in; the card's turn-on answered
   unlinked, red first), `TokenHolderTest.anUnlinkedReportEndsOnlyTheSessionItWasAbout`, `AccountClientTest` (holder
   signed out; a late report leaves a newer sign-in).
2. **Main app reminder form a11y** (4872514): day buttons (`DayToggle`), the device and Done check rows and the On row
   are `toggleable` with their role. `ReminderFormSemanticsTest` (Robolectric Compose, `app/src/testDebug`; compose
   ui-test, androidx.test core/ext-junit and `ui-test-manifest` added to :app's test deps as in :wellbeing), red first.
3. **This phone named as the account names it** (68bac6c): the device list's name for this phone's device (kv
   `everyday.name`, kept on join and every round, so a rename follows) goes into its `device_meta`; the model only
   while none is known; an unlinked erase forgets it. `AccountDeviceNameTest`, red first.
4. **Empty Home day** (bd73935): `HomeModel.noUsageText` names Usage Access only when it is off; with access on
   "Nothing counted today yet. Time on this phone shows here as you use it." (new copy for the owner). Test first.
5. **Joined phone's zone** (656474f): once a pull read everything (kv `st.pulled`, set by `SyncEngine`'s round) and no
   zone is stored, a PAIRED phone guesses its zone with the lowest stamp (`zoneIfUnset`), as wellbeing #20/#36. Left:
   between two guesses the higher device id still wins. `JobZoneTest` (red first), `SyncEngineTest`.
- **PR #38 review fixes:** (1) no erase claimed for the main app: on a report its shared sign-in ends and it asks to
  sign in again on its next start (`UnlinkedReportTest` in :app). (2) The mark and the report name the token the
  refused call itself sent: `Http` puts it on the 401 `device_unlinked` `ApiError.refusedBearer` (never in
  `toString`), `HttpEverydayApi` for a refresh refused as unlinked, `EverydayRunner` passes it on;
  `AccountClient.lastToken` is gone (`HttpBearerTest`, `AccountClientTest`, `UnlinkedSignInTest`: T1 sent, T2 handed
  out meanwhile, 401 for T1 → mark hash(T1), card Sign in). (3) No token known: the mark is the account's token at the
  unlink, none when the account already says signed out; "any" only if the account can't be asked (the safe side:
  signed out here until the account says signed out or a sign-in finishes here). (4) Checked, not bugs: the main
  app's `st.pulled` is in its LocalDb, deleted whole on every account-gone path (unlink, sign-out here, "Sign in
  again" → forget); wellbeing's `everyday.name` is kept by Delete everything and the on-phone delete because the
  device stays (the next round refreshes it), and the unlinked erase removes it.
- **Unit tests:** `:app` 489 (1 skipped), `:wellbeing` 402 (1 skipped), `:core` 84, `:account` 61, 0 failed.
- **Lint:** `:wellbeing:lintDebug :app:lintDebug` pass.
- **Not run:** `loop gate`, emulator/adb (the controller's device check), assemble.

## Device pass findings (fix/devpass-findings, from develop bcca39b, 2026-12-07)
The emulator pass's seven findings, rulings as given, one commit each with its test first. The controller re-runs
the device pass; no emulator or adb was run here.
1. **Main app sign-in on a web-first account** (4bc4ecd): "empty" (fresh code allowed) now counts only *keyed*
   devices (`DeviceView.keyed`, both keys present), in the sign-in snapshot and in the claim's re-read
   (`writeCheckAsFirst`). Signal and why it is safe: My Digital Wellbeing's web sign-ins and app register
   *keyless* everyday devices (`everyday: true`, no keys; the server sends `boxPub`/`signPub` null). A root reaches a
   device only by being made there, by a typed code (needs the check) or by pairing (the claimer's keyed device), so a
   keyless device can never hold one. A keyed device without a check still blocks (it may hold a root that never wrote
   the check), and the server's write-once check (409 `exists`) still refuses a second root. **Not fixed (needs the
   server):** a keyed device that never had a vault (e.g. a main-host browser sign-in left at the code step) still
   blocks; telling it apart needs a server field (say a per-device `vault` flag set when it first writes vault data or
   the check). The web's own "empty account" rule may want the same keyless change (onelifestack-app; not touched).
   Tests: `keylessEverydayDevicesDontBlockAFreshCode`, `aKeyedDeviceWithoutACheckStillBlocksAFreshCode`,
   `aKeyedDeviceAppearingNextToKeylessOnesStillRefusesTheClaim`, `aKeylessEverydayDeviceReadsAsNotKeyed` (2 red first).
2. **Erases keep the reminder zone** (8943162): Delete everything stamps the kept zone again above the wipe point (so
   the next pull keeps it, and it goes back up); the unlinked erase and the on-phone delete put it back as it was. None
   stored: the phone's zone is guessed even signed in with sync on. 4 runner tests (red first);
   `deleteEverythingAsksThenDeletesOnTheServerAndHere` now allows the zone's settings change in the outbox.
3. **Switch/check rows say their state** (bee8faa): `toggleable(role)`; `SwitchRowSemanticsTest` (Robolectric
   Compose, red first on ToggleableState).
4. **Home refreshes when the background import ends** (`ScreenTime.onImportDone`, wired from `MainAppImport`'s done).
   Test `homeLeavesBringingYourScreenTimeOverOnceTheImportIsDone` (red first).
5. **Signed out after an unlink, the card offers Sign in** (`ScreenTime.signedIn`, `Screen.Home.handoverSignedOut`,
   `handoverSignIn`); "Turn sync on" does nothing then. New copy `AppController.HANDOVER_SIGN_IN` for the owner.
6. **Tab labels whole at font 2.0**: up to two lines, `BasicText` autoSize (floor 7 sp = 14 sp at 2.0).
   `TabBarFontScaleTest` (360 dp, 2.0: no overflow/ellipsis, all characters, tabs >= 48 dp; red first).
7. **A round when the app comes to the front** with sync on, at most every 5 min (`ForegroundRound`, kicks the existing
   `syncSoon`). `ForegroundRoundTest` + a controller test.
- **Review of #36 (fix round, one commit each, test first):** (1) `keyed` = either key present (a one-key reply is
  keyed: fail closed; a5092c6). (2) Tab labels at most 40 dp tall, line height follows the size, custom autoSize
  `WholeWords` (no overflow in width/height/lines, never inside a word, 7 sp floor); the bar is 98 dp at 2.0 instead of
  122, every label inside it (27188dc). (3) Delete everything's zone guess is madeUp (lowest stamp) and the delete keeps
  the answered wipe point as `everyday.wipedAt`, so the next pull doesn't forget the guess (5cea124). (4) AppModel
  `onCleared` → `controller.close()` clears its import listener if still current (3132600). (5) the foreground window is
  spent only when a round will start (`syncSoonFresh`: false while one runs); controller test wires a real
  `ForegroundRound` (see git log). (6) `putZoneBack`'s no-queue choice commented (4a34262).
- **Unit tests:** `:wellbeing` 386 (1 skipped), `:app` 482 (1 skipped), `:core` 82, 0 failed (`:account` untouched).
- **Lint:** `:wellbeing:lintDebug :app:lintDebug` pass.
- **Not run:** `loop gate`, emulator/adb (the controller's device pass), assemble.

## Finishing PR #31 (issue #33, on feat/issue-24, 2026-12-07)
The owner's rulings on the independent review of PR #31, one commit each, then the review fixes. Nothing pushed
from here; the worker pushes. The 360 dp / font 2.0 / TalkBack device check is owed under #25, so PR #31 now says
`Refs #24` and `Closes #33`.
- **Follow-up (2026-12-07), develop merged (#26, #27, #30) at b5c0742:** CLAUDE.md/STATUS.md keep both sides;
  `wellbeing/build.gradle.kts` keeps this branch's test deps (already incl. develop's Robolectric). #30's
  `syncChangedSoon()` wraps this branch's `turnOn` (so the keep-local path on `device_unlinked` tells the main app
  too) and now also follows Delete everything (17b13e0; an unlinked erase turns sync off). Review row 6 below is now
  fixed (3d79a1c): `everSynced` = a push the server accepted (kv `everyday.pushed`) or a pull cursor, not a device id
  or queued outbox alone; test `aSecondTurnOnAfterAFailedFirstPushStillKeepsNeverSyncedHistory` (failed first).
  Unit tests: `:wellbeing` 370 (1 skipped), `:app` 476 (1 skipped), `:core` 82, 0 failed (`:account` untouched).
  Not run: lint, assemble, `loop gate`, emulator. PR #31 body has a matching "Follow-up" section.
- **1 Never-synced history survives turn-on (review #1, #8; 72abb789):** `EverydayRunner.turnOn` reads
  `Everyday.everSynced` before setting the choice on. That means a device id now or before, a cursor, a wipe point or
  a queued change. A `device_unlinked` answer (on any step, the switch-off after a failure included) erases only when
  that snapshot is true. Otherwise: history kept, sync off, no notice, this app's sign-in dropped, and Settings says
  `AppController.SYNC_SIGN_IN_AGAIN`. The old row 2 ("rejected") in the review table below is overruled by this.
  - Tests: `neverSyncedHistorySurvivesDeviceUnlinkedWhileTurningOn` replaces
    `deviceUnlinkedWhileTurningOnErasesAndLeavesSyncOff`, plus
    `aPhoneThatSyncedBeforeStillErasesWhenTurningOnFindsItUnlinked`,
    `neverSyncedHistorySurvivesAnUnlinkedSwitchOffAfterAFailedFirstPush` and
    `turningOnWithAnUnlinkedSignInKeepsThisPhonesHistoryAndSaysSignInAgain` (Settings).
  - **Red first:** the runner and Settings tests failed with the old unconditional erase put back (2 failed).
- **2 The notices fit at large font (review #2; 7628c6d6, 7f26e1ec):**
  - One notice at a time: the unlinked one first, the history reset after its OK.
  - The notice is capped at the larger of 40% of the screen's height and 128 dp. Its text scrolls, and OK sits
    outside the scroll.
  - `NoticeLayoutTest` (Robolectric Compose, native graphics, SDK 34, `src/testDebug`) covers 360x640 dp at font scale
    2.0. OK is shown and at least 48 dp; a line of text and the tab bar show; the notice is at most 40% tall; the
    screen's title shows. After OK, the second notice shows. A third case covers 640x360 (landscape).
  - **Red first:** the first version's two-notice case failed on the old layout (second OK off screen).
  - **New test-only dependencies** (the ruling's test, not otherwise approved):
    - `compose ui-test-junit4` (from the BOM, 1.9.3)
    - `androidx.test` core 1.7.0 and ext-junit 1.3.0 (the versions androidTest already uses; they lift ui-test's
      1.5.0, which isn't in the offline cache)
    - `ui-test-manifest` as `debugImplementation`: its empty host activity goes into debug builds only, so the test
      lives in `src/testDebug`.
- **3 Prune without loading the outbox (review #3; df12ce6f, 7f26e1ec):** `Retention.prune` reads the outbox 500
  changes at a time (`LocalStore.outboxAfter`, keyset by `seq`; Room `select … where seq > :after order by seq
  limit`). It scans only when the cutoff differs from kv `everyday.prunedBefore`; old rows are still dropped every
  round. Test: `aLongOutboxIsPrunedInPagesAndOnlyWhenTheLineMoves` (50 000 changes).
  - Never read whole: half pruned. The same day reads nothing again; the next day prunes again.
  - Not seen red: it was written with the fix. The old code read the whole outbox, which the test refuses.
  - The Room query is not run by any test (SQLCipher is native). A change to an old row queued later on the same day
    waits for the next day's scan; the server deletes it on arrival.
- **4 Delete always offered and always answers (review #4; 47586bc6, 7f26e1ec):**
  - Signed out, Sync & data offers `Everyday.DELETE_LOCAL` ("Delete all screen-time data on this phone", its own ask
    copy). `EverydayRunner.deleteLocal` empties the everyday tables and the outbox here and makes no call. A failure
    says `DELETE_LOCAL_FAILED`, not "check your connection".
  - A Delete everything answered `device_unlinked` that erased nothing says `DELETE_UNLINKED`. If the account still
    looks signed in (the main app's token), the on-phone delete is offered in its place (`Screen.Settings.localDelete`).
  - Tests: `signedOutTheDeleteStillWorksOnThisPhoneOnly` replaces `signedOutThereIsNoDelete`, plus
    `signedOutKeepItDeletesNothing`, `aDeleteAnsweredUnlinkedThatErasedNothingSaysSo`,
    `aLeftoverUnlinkedNoticeDoesntHideADeleteThatErasedNothing` and
    `aFailedOnPhoneDeleteSaysSoWithoutBlamingTheConnection`. Not seen red: they fail by construction on the old code
    (no button, null error).
- **5 Minor (72abb789, df12ce6f):**
  - `Retention.zone` wraps `ZoneId.of` in `runCatching`, falling back to the phone's zone. It can't be red first:
    `AccountSettings.read` already drops a bad zone.
  - An unlinked erase that erased calls the runner's `erased` hook. `ScreenTimeService` wires it to `checkSoon`, as
    Delete everything does. Test: `anUnlinkedEraseInTheRoundAsksForAReminderCheckOnce`.
  - `everyday.notice` holds a kind (`unlinked` / `removed`). `Everyday.noticeKind` rewrites the copy an earlier build
    stored (frozen `LEGACY_*` strings, checked equal to 53672b45). Tests: `theNoticeIsStoredAsAKindAndAnOldCopyStillReads`
    and `anUnlinkedNoticeStoredAsCopyByAnEarlierBuildStillShowsUntilOk`.
- **New copy for the owner's review:** `AppController.SYNC_SIGN_IN_AGAIN`, `Everyday.DELETE_UNLINKED`, `DELETE_LOCAL`,
  `DELETE_LOCAL_ASK`, `DELETED_LOCAL`, `DELETE_LOCAL_FAILED`.
- **Review** (android-reviewer on 53672b45..7628c6d6, without my reasoning):
  | Finding | Label | Done |
  |---|---|---|
  | 1 `NoticeLayoutTest` fails in `testReleaseUnitTest` (host activity is debug-only) | accepted | moved to `src/testDebug`; `testReleaseUnitTest` passes |
  | 2 The signed-out delete keeps the device, so the hour in progress is recounted from 0 and, once signed in, replaces the server's; copy promised "untouched"; a read under way commits after it | accepted in part | the read under way is refused (tracker version), the copy says only "nothing is deleted from our server" and names the settings it empties. **For the owner:** the partial in-progress hour remains (fixing it needs a per-hour guard or dropping the device, which re-pulls everything) |
  | 3 Main app holds the sign-in: after a never-synced unlinked delete, Settings still looks signed in and offers only the delete that fails | accepted | the on-phone delete is offered there (`localDelete`), tested |
  | 4 Two notices halve the cap; in landscape the text gets 0 dp and OK shrinks below 48 dp | accepted | one notice at a time, 128 dp floor, text at least a line; landscape test |
  | 5 A notice left from an earlier erase hides the answer of a delete that erased nothing | accepted | before/after comparison; tested |
  | 6 "Ever synced" means "ever had a device": a first join whose push failed, later unlinked, erases unsent history | rejected, for the owner | the ruling defines the snapshot as "a DEVICE (or queued/synced rows)". This is the edge the advisor flagged too |
  | 7 A failed on-phone delete said "check your connection" | accepted | `DELETE_LOCAL_FAILED`, tested |
  | 8 Prune's daily mark also skipped dropping old rows; other whole-outbox reads (`forgetBefore`, `backfill`, `ReKey`); Room `outboxAfter` untested | accepted in part | rows dropped every round. The other reads are older code, left for a follow-up. Room query untested (native SQLCipher) |
  | 9 Test gaps: `serverOff` → keep-local, the copy checked by `contains` | accepted in part | keep-local test added; the copy constants are pinned by use |
- **Not reviewed:** the review-fix commit 7f26e1ec came after the reviewer's range.
- **Run:**
  - `:wellbeing:testDebugUnitTest lintDebug assembleDebug assembleRelease` passed at 7628c6d6: 298 tests, 0 failed,
    1 skipped (already there).
  - After the review fixes (7f26e1ec): `:wellbeing:testReleaseUnitTest` passed, and
    `:wellbeing:testDebugUnitTest lintDebug assembleDebug assembleRelease` passed: 302 tests, 0 failed, 1 skipped
    (already there). EverydayRunnerTest 25, SyncSettingsTest 28, RetentionTest 10, NoticeLayoutTest 3.
- **Not run:** `loop gate android` (refused: needs approval), any emulator, adb or phone (the device check is #25's),
  `:app`/`:core`/`:account` tests (only `:wellbeing` and new catalog entries changed).
- **PR #31 body:** below, for the worker to apply after the push (`gh pr edit 31 --body-file`); not applied from here.

<details><summary>PR #31 body</summary>

```markdown
Refs #24
Closes #33

Wellbeing sync edges: Delete everything, 401 `device_unlinked`, bare 404, retention outbox (see STATUS.md), then
the owner's rulings on the independent review (#33):

1. **Never-synced history survives turn-on.** `turnOn` snapshots whether this phone ever had a device (or queued /
   synced rows) before setting sync on. A `device_unlinked` answer erases only if it had; otherwise the history
   stays, sync is off, no notice, and Settings says to sign in again.
2. **The notices fit at large font.** One notice at a time, capped at max(40% of the height, 128 dp); the text
   scrolls, OK stays in view. Robolectric Compose test at 360x640 dp and 640x360 dp, font scale 2.0: OK (≥ 48 dp),
   a line of text and the tab bar are displayed. Adds test-only `ui-test-junit4` (+ `androidx.test` core/junit at
   the androidTest versions) and debug-only `ui-test-manifest`.
3. **Prune without loading the outbox.** 500 changes per page (keyset by seq), and only when the cutoff moved;
   tested with a 50 000-change outbox.
4. **Delete always available and always answers.** Signed out (or refused as unlinked while still looking signed
   in): "Delete all screen-time data on this phone", local only, says so. A delete answered unlinked that erased
   nothing shows a message.
5. **Minor:** `Retention.zone` falls back on an unreadable zone; a background unlink erase re-arms the reminders;
   the notice is stored as a kind, with an earlier build's stored copy migrated on read.

Independent review of these commits: 9 findings, 7 accepted (fixed, with tests), 1 accepted in part with the
remainder for the owner (the signed-out delete's partial in-progress hour), 1 rejected per ruling 1's definition
(a first join whose push failed counts as synced). Table in STATUS.md.

Tests: `:wellbeing:testDebugUnitTest` 302 run, 0 failed, 1 skipped (already there); `testReleaseUnitTest`,
`lintDebug`, `assembleDebug`, `assembleRelease` pass.
Not run: `loop gate` (refused to the worker), emulator / device (the 360 dp, font 2.0 and TalkBack check is #25).

🤖 Generated with [Claude Code](https://claude.com/claude-code)
```
</details>

## Wellbeing sync edges (feat/issue-24 from develop 3efa9aa, 2026-12-07)
Left over from #19 after PR #22. Robolectric is now in `:wellbeing`'s tests too (owner's yes, 6 Dec 2026).
- **1 Delete everything:** Settings → Sync & data shows "Delete everything" whenever signed in (sync on or off), as the
  privacy copy promises. Tapping it shows what it deletes, then "Delete it all" / "Keep it". Confirming runs
  `EverydayRunner.deleteEverything` (bounded). That calls `DELETE /api/everyday`, then clears the local everyday tables
  and the outbox; Settings then says "Deleted. …". A failure deletes nothing here and says so. The reminders go too, so
  a reminder check is queued (`checkSoon`). The privacy copy (`ui/Nav.kt`) was left unchanged: the button sits where it
  says. New copy for the owner's review: `Everyday.DELETE*`, `EverydayRunner.UNLINKED`.
- **2 401 `device_unlinked`:**
  - **`:core`:** `Http.send` no longer renews on that answer (`ApiError.DEVICE_UNLINKED`).
  - **`:account`:**
    - `HttpTokenEndpoint.refresh` reads the problem `code` on a 401: `TokenRefused("device_unlinked")`.
    - `TokenHolder` signs out as for any refusal, but keeps the reason in `Secrets.UNLINKED`. It survives a restart,
      and any new sign-in, held token or sign-out clears it.
    - `checkedAccessToken()` and `checkedRenew()` throw the new `DeviceUnlinked` (not an `IOException`).
    - `AccountService` passes it over the binder as `IllegalStateException("unlinked")`, so the main app's refresh
      reaches the borrowing apps too. `AccountClient.accessToken()` and the new `renew()` map it back. An older
      holder sends "unlinked", which an older client reads as offline.
    - The main app's own calls (`TokenHolder.accessToken`/`renew`) are unchanged.
  - **`:wellbeing`:**
    - `HttpEverydayApi` turns `DeviceUnlinked` into 401 `device_unlinked`.
    - `EverydayRunner` (round, turn on, turn off's switch, delete) calls `Everyday.eraseUnlinked`. In one transaction
      it erases the everyday tables, the outbox, the device id, former ids, cursor and wipe point. It also turns sync
      off and keeps the notice. It runs `NonCancellable` and only when the phone had a device or sync on, so it
      happens once.
    - Later rounds make no call (no device), so `syncNow` no longer retries forever.
    - Any other 401 erases nothing.
  - **The notice:** `UnlinkedNotice` (kv `everyday.notice`, written in the erase's transaction) shows above every
    screen like the history-reset notice (`OneTimeNotice`, polite live region, a 48 dp OK) until OK, and in Settings →
    Sync & data meanwhile. OK removes it for good. Tests: `theUnlinkedNoticeShowsAboveEveryScreenUntilOk` (red first)
    and `aRemovedPhonesNoteIsNotTheUnlinkedBanner`.
  - **Sign-in:** an API `device_unlinked` also drops this app's own sign-in (`signOutUnlinked`), as the web forgets
    it. The main app's sign-in is left to the main app.
  - **Not covered (owner's decision):** with sync off the job makes no call, so an unlink isn't noticed until sync is
    turned on again or Delete everything is used.
    - This app's own sign-in: noticing would need a refresh while sync is off.
    - The main app's sign-in: the main app refreshes anyway, so asking it over the binder each round would notice it
      with no new traffic. That's a choice, not done here.
- **3 Bare 404:** a push answered 404 now asks `GET /api/devices` first. Re-registering happens only when this device
  is really gone. Otherwise the round fails and the outbox stays.
- **4 `Retention.zone`:** `"Not/AZone"` was already safe: `AccountSettings.read` drops an unparseable zone, so
  `ZoneId.of` is never reached with it. `RetentionTest.aZoneThisPhoneCantReadFallsBackToThePhones` pins that; it
  passed before any change. No code change.
- **5 Tests:**
  - `Retention.prune` now also drops queued changes of rows dated before the line (hour start, session start, event
    time). Test: `queuedChangesOfPrunedRowsAreDroppedNotPushed`, red first.
  - `HistoryResetTest` (Robolectric, real SharedPreferences): mark, then pending, then seen, across new instances.
- **Tests added:**
  - `EverydayRunnerTest`: bare 404, `device_unlinked` on a pull, `device_unlinked` while turning on, and a plain 401.
  - `DeviceUnlinkedTest`: real `TokenHolder` + `Http` + `HttpEverydayApi` over a wire. Covers unlinked from the API,
    from the refresh, from the refresh after a 401, and a plain refusal.
  - `SyncSettingsTest`: delete asks and then deletes (server DELETE, local rows and outbox cleared), with sync off,
    Keep it, a failure, and signed out.
  - `TokenHolderTest`, `HttpTokenEndpointTest`, `AccountClientTest` (Robolectric) and `HttpBearerTest`.
- **Red first:**
  - Seen red: the retention outbox test, the account tests (as compile errors), and the runner, DeviceUnlinked and
    bare-404 tests (behavioural failures).
  - Never run red: `HttpBearerTest` (written with the fix), `SyncSettingsTest` (red only as compile errors).
  - Pins existing behaviour: `HistoryResetTest`.
- **Review** (android-reviewer on 3efa9aa6..ac4fcd02, without my reasoning):
  | Finding | Label | Done |
  |---|---|---|
  | 1 With sync off, an unlinked phone is never erased: the round makes no call | deferred to the owner | noticing it needs a call (a refresh or the API) while sync is off, and "nothing leaves the phone until sync is on" forbids that. Delete everything still works |
  | 2 Turning on with an unlinked sign-in erases history that never left the phone | rejected, then **overruled by the owner** (issue #33 ruling 1, done above) | API.md and R19 erase the device's local data on `device_unlinked` whatever its origin; the guard is only there so it happens once |
  | 3 Every delete failure said "Nothing was deleted, check your connection" | accepted | test first: unlinked shows only the notice, a 401 says sign in, other failures say what stayed on the phone. `checkSoon` runs in a `finally` |
  | 4 Leaving Settings mid-delete could skip the local clear after the server deleted | accepted | `EverydayRunner.deleteEverything` runs `NonCancellable`, still bounded |
  | 5 After an API `device_unlinked`, the app still looked signed in, so the switch could erase again | accepted | test first: `TokenHolder.signOutUnlinked()` and `AccountClient.signOutUnlinked()` drop this app's own sign-in and keep the reason. The holder's sign-in is left to the main app |
  | 6 `Retention.prune` parsed the whole outbox on every read | accepted | test first: the read's `pruneHere` drops rows only; the round's `prune` drops the outbox entries before the push |
  | 7 The KDoc said a failed `UNLINKED` write is "said again" | accepted | comment fixed: it reads as a plain sign-out |
  | a11y: "Deleted." isn't announced | accepted | Settings' note is a polite live region |
  | a11y: focus lost when "Delete everything" is tapped; "Delete it all" has no warning colour | rejected | same pattern as the reminder delete already in the app |
- **Not done (needs dependencies the owner hasn't approved):** Compose UI tests of the buttons (`ui-test-junit4`)
  and WorkManager tests (`work-testing`). Robolectric alone can't click Compose. The delete flow and the notices are
  tested at the controller and runner level.
- **Run:** `:core :account :app :wellbeing testDebugUnitTest --rerun-tasks` passes:
  | Module | Tests | Failed | Skipped |
  |---|---|---|---|
  | core | 77 | 0 | 0 |
  | account | 57 | 0 | 0 |
  | app | 427 | 0 | 1 (already there) |
  | wellbeing | 288 (after the review fixes and the notice) | 0 | 1 (already there) |

  `lintDebug` (wellbeing, account, app), `:wellbeing:assembleDebug assembleRelease`, `:app:assembleRelease` and
  `:wellbeing:compileDebugAndroidTestKotlin` all pass.
- **More tests:** `deviceUnlinkedOnTheSwitchOffErases` and `deviceUnlinkedOnThePresencePingErases`. They pin code
  from the first commit and were never seen red.
- **`TokenHolder.discard`:** removes the tokens before writing the unlink reason. Otherwise a token read outside the
  lock could clear it in between.
- **Not reviewed:** the review-fix commit and the notice commit came after the reviewer's range (3efa9aa6..ac4fcd02).
- **Not run:**
  - `loop gate`: refused (it needs approval this worker can't give).
  - Any emulator or phone run: `adb` was refused.
  - The 360 dp, font scale 2.0 and TalkBack checks of the history-reset notice, the unlinked notice and the new
    button. Their code follows the existing patterns (48 dp minimum, theme text styles, live regions); that is not a
    device check.

## Wellbeing handover from the main app, one notification per slot (feat/issue-23 from develop 3efa9aa6, 2026-12-07)
p2b Task 4 (#13, #15 fix 2). Not done: the emulator pass and `loop gate` were never run (see "Not run").

### Develop merged, sync said at once, reinstall keeps reminders (2026-12-07)
- **Merged origin/develop** (#26 site, #27 zone repair) at 0a6289f: CLAUDE.md/STATUS.md keep both sides;
  `OnboardingFlowTest.controller()` has develop's `zone`/`store`/`log` and this branch's `tabsData`; the auto-merged
  main-app `AppController` (`zoneIfDone` at a DONE start) compiled and passed as is.
- **Sync said at once** (7ce7194): the main app learned the wellbeing app's sync only with STATE/IMPORTED, so its
  "no longer reaches your account" block could stay ~15 min after sync was turned on in the card. New provider call
  `Handover.SYNC` (extra `wellbeingSync`, answers `ok`, no database opened). The wellbeing app sends it in the
  background (`ScreenTimeService.syncChangedSoon`) after every turn-on/turn-off (Settings or the card; a failed
  turn-on says off), only once the main app was told (`MainAppSync`). An older main app answers nothing and hears it
  with the next STATE. Tests (failed first): `HandoverSyncTest` (flag off, SYNC on, `syncGap()` false; off again),
  `MainAppSyncTest` (told only after the handover; an unreachable main app is logged).
  Not covered: a Home already on screen in the main app shows the change at its next read (`handedOverChanges` only
  emits on the mark), and sync switched off by a round (device removed from the account) still waits for the next STATE.
- **Reinstall** (82f102f): `HandedOver.active()` was `marked && wellbeingInstalled`, so a reinstalled wellbeing app
  (not onboarded, nothing imported) left the main app silent. `mark()` now stamps `handed_over_at`; a mark older than
  the wellbeing app's `firstInstallTime` is ignored until the next IMPORTED stamps it again. An update keeps
  `firstInstallTime`; a mark with no time counts as older (fail open). Wall clock on both sides: a clock set back
  between import and reinstall could still hide it. Test (failed with the check off): `WellbeingReinstallTest`.
- **Ran here** (`--max-workers=2`, one module at a time): `:app:testDebugUnitTest` 476 (1 skipped),
  `:wellbeing:testDebugUnitTest` 330 (1 skipped), `:core:testDebugUnitTest` 81, 0 failed. **Not run**: lint, assemble,
  `loop gate`, emulator/adb (the pass runs under #25).

### Controller's rulings on the independent review of PR #30 (#32, 2026-12-07)
PR #30's new body (with "Refs #23", since the emulator pass is owed under #25, and "Closes #32") is written but not
applied: `gh pr edit` was refused to this worker, so the worker applies it. Each ruling is its own commit; nothing
was pushed.
| Ruling | What changed | Test |
|---|---|---|
| 1 Sync gap | Main app: `Handover.State.syncOn`; the wellbeing app sends its sync on STATE and IMPORTED; the moved block says "Sync is off in My Digital Wellbeing, so this phone's screen time no longer reaches your account…". Wellbeing: Home's handover card asks first ("Bring them over"), and when the main app syncs and this app doesn't, it says so and offers sync, switched on. Declined: the card says what happens once moved, then the gap, each with "Turn sync on" | `HandoverOfferTest`, `HandoverCardTest`, `OnboardingFlowTest.theMovedBlockSaysPlainly…`, `HandedOverTest`, `HandoverAnswersTest` |
| 2 Fail open | `Lookup.Unknown`, a timeout, an exception or a main app too old to ask: this app shows its own reminders | `OneNotificationPerSlotTest`, `MainAppAskTest` |
| 3 Screens react | The main app watches the mark (`HandedOver.changes()`): Reminders, Screen time and their pages leave for Home, the tabs go, Back skips them, saves are refused | `OnboardingFlowTest.aHandoverWhileRemindersIsOpen…`, `aScreenTimeReadStartedBeforeTheHandover…` |
| 4 Re-import | Once handed over, `state()` reports `hasData` without opening the database; the wellbeing app imports again and tells again | `HandoverAnswersTest`, `ImportFromMainAppTest.handedOverThereButNoMarksHere…` (passed without a wellbeing change) |
| 5 Import off Home | `refresh()` no longer imports. `MainAppImport`: single flight, run from the 15-minute job after the reminder check and in the background after the yes, with a 120 s deadline (`TooSlow`). Export pages by keyset (hours by `(app_id, hour_start)`, the primary key's order) | `MainAppImportTest` (10 s pages: `start()` returns at once), `RoomHandoverPagesTest` (incl. EXPLAIN QUERY PLAN, no sort) |
| 6 Timeout | `MainAppAsk`, 3 s limit | `MainAppAskTest` (virtual time ends at 3000) |
| 7 CI cache | `~/.m2/repository/org/robolectric`, keyed on the Robolectric version in `libs.versions.toml` | CI |

Ruling 5's "`refresh()` still returns promptly" is tested on `MainAppImport`, because `refresh()` no longer calls the
import at all (it is `readNow()` then `today()`). The literal test with `ScreenTimeService.refresh()` wasn't written:
the service has a private constructor and needs the Android Keystore (`SecretStore`) and SQLCipher (`LocalDb`),
neither of which runs under Robolectric. Testing it that way needs the service split up first.

After the first try (right after the yes), only the 15-minute job carries the import on, for example once Usage Access
is turned on, or for a re-import. That is all ruling 5 names, so the card says "usually within 15 minutes; some phones
delay that" rather than promise sooner. **For the owner:** should opening the app also try?

**Design choice (mine, for the owner):** the wellbeing app now asks before the first import. I read that from
ruling 1's "handover screen" together with ruling 5's "after the user says yes". Without the yes nothing moves.

**Review of the fixes** (android-reviewer on 8f69dc07..a6aa8863, without my reasoning):
| Finding | Label | Done |
|---|---|---|
| 1 A re-import after the handover re-stamped old reminders | accepted | the main app's own stamps are kept, nothing queued. Test: `aReimportAfterTheHandoverKeepsTheMainAppsStamps…` |
| 2 The hours page sorted the whole table per page | accepted | keyset in the primary key's order. Test: `everyPageReadsAnIndexRangeWithoutSorting` |
| 3 After the yes the card promised more than was true | accepted | `Pending`: waiting for Usage Access, or under way; the gap is said as what happens once moved. Tests: `HandoverOfferTest`, `HandoverCardTest` |
| 4 An older card read could bring the question back | accepted | generation guard. Test: `anOlderCardReadNeverBringsTheQuestionBack` (written with the fix; fails with the guard switched off: the question comes back) |
| 5 The card has no "Not now" | deferred to the owner | product choice |
| 6 The gap line was stale on the flip; `showTab` could race the flip | accepted | the gap is read with the flip (test failed first: `aHandoverWatchedWhileHomeIsUpSaysTheGapAtOnce`); the race is closed by a re-check (no deterministic test) |
| TalkBack: the sync row wasn't read as a switch | accepted | `toggleable(role = Switch)` |
| Duplicates with an old main app or a blocked cross-app start | accepted risk | ruling 2 chooses two notifications over none |

- **Ran here**: `:core:test :account:testDebugUnitTest :app:testDebugUnitTest :wellbeing:testDebugUnitTest
  :app:lintDebug :wellbeing:lintDebug :app:assembleDebug :wellbeing:assembleDebug :app:compileDebugAndroidTestKotlin
  :wellbeing:compileDebugAndroidTestKotlin` → BUILD SUCCESSFUL. core 81, account 51, app 458 (1 skipped), wellbeing
  314 (1 skipped), 0 failed. `--rerun-tasks` failed on a Windows file lock (`:account` classes.jar held open), so
  this run reused up-to-date tasks.
- **Not run**: `loop gate android` (refused to this worker), adb and the emulator (the pass for #23 runs under #25).
- **For the owner**: the card has no "Not now" (finding 5); the sync switch is on by default (ruling 1). The note
  below about an old main app is reversed: it now gives **two** notifications per slot, not none.
- **Main app (`:app`)**: `HandoverProvider` (authority `com.onelifestack.app.handover`, `call()` only, no query or
  writes) hands this phone's own usage hours, sessions, pickups and reminder events, the app names, and the reminders
  and settings over to My Digital Wellbeing. It is exported under the signature permission
  `com.onelifestack.permission.ACCOUNT`, and every call checks the caller's signing key, because Android doesn't apply
  a provider's permissions to `call()`. When the wellbeing app says it imported, the `HandedOver` mark
  (SharedPreferences `handover`) stops usage reads and reminders: no tick, the alarm is cancelled and the
  notifications are cleared. Home then says "Screen time has moved to My Digital Wellbeing" and has an Open button.
  The bar loses Screen time and Reminders, and sync still runs. Uninstalling the wellbeing app brings both back.
- **Wellbeing (`:wellbeing`)**: `ImportFromMainApp` runs after onboarding, on each start and job, until it's done.
  (Superseded by ruling 5 above: after the yes, then on the job only, never on a start.)
  It waits until this app has usage access and can show notifications, and until the main app has something to hand
  over. It
  writes everything under this phone's own id through `Own`, in one transaction, so nothing is counted or queued
  twice. Then it tells the main app. If the tell fails, the next start retries it without importing again. With no
  main app installed it does nothing.
- **One notification per slot**: while the main app still shows reminders, `MainAppReminders` leaves those ids to it.
  ~~An old main app that can't be asked counts as showing them all~~ (reversed by ruling 2: it counts as showing none).
  **New this run** (failing test first): once told, the wellbeing app stopped asking. A main app that was reinstalled
  or had its data cleared then posted the same slot as this app. Now each check asks. A told main app that says it
  wasn't handed over has the marks dropped and is left its reminders. The next start imports again and tells it
  again. That repeat import brings usage and events only (`FIRST` mark), so reminders and settings edited here stay.
  After the handover, a main app that doesn't answer no longer silences this one.
- **Tests (issue list)**: import idempotent (`ImportFromMainAppTest.theImportIsIdempotent`). No main app is a no-op
  (`noMainAppNothingToImport`, `AndroidMainAppTest.noMainAppInstalledTheImportIsANoOp`, Robolectric). Another
  signature is refused (`HandoverProviderTest.aCallFromAnAppWithAnotherSignatureIsRefused`, Robolectric). **New:** the
  same key on another uid is answered (`anotherAppSignedWithTheSameKeyIsAnswered`). Both apps on, one slot, exactly one
  notification: `OneNotificationPerSlotTest` (7 cases, two new). The main app's screens go away:
  `OnboardingFlowTest.afterTheHandoverHomePointsToWellbeingAndTheTwoTabsAreGone`.
- **Ran here** (`--rerun-tasks`): `:core:test :account:testDebugUnitTest :app:testDebugUnitTest
  :wellbeing:testDebugUnitTest :app:lintDebug :wellbeing:lintDebug :app:assembleDebug :wellbeing:assembleDebug
  :app:compileDebugAndroidTestKotlin :wellbeing:compileDebugAndroidTestKotlin` → BUILD SUCCESSFUL, after the review
  fixes. The app ran 444 tests and the wellbeing app 289; each had 1 skip that was already there, and 0 failed. Lint
  had no errors (warnings not compared).
- **Review** (android-reviewer on 3efa9aa6..cf056e7f, without my reasoning). Each accepted fix had its test fail first:
  | Finding | Label | Done |
  |---|---|---|
  | 1 The main app was told to stop even when this app has no usage access or notifications | accepted | `ready` (usage access and notifications) gates the import and the tell. Test: `notImportedNorToldUntilThisAppCanCountAndShowReminders` |
  | 2 With wellbeing sync off (the default), this phone's usage stops reaching the account after the handover | done under ruling 1 | see the rulings table above |
  | 3 The reminder import re-stamps the main app's values over newer edits; a starter deleted there stays on here | accepted | a newer field synced in from another device stays, and a deletion is carried over. Tests: `aNewerEditFromAnotherDevice…`, `theMainAppsValueBeats…`, `aReminderDeletedInTheMainApp…` |
  | 4 A `com.onelifestack.app` signed with another key was trusted if it answered | accepted | the key is checked before asking. Test: `aPackageOfThatNameSignedWithAnotherKeyIsNotAskedEvenIfItAnswers` |
  | 5 A signed-out or empty main app was handed over for good | accepted | `hasData` false means not yet. Test: `aMainAppWithNothingToHandOverIsNotToldYet` |
  | 6 Today's pickups were counted twice | accepted | only days before today come over. `importsOnceAndMarksDone` changed to assert it |
  | 7 Heavy work in the main app on every check; the 3 s limit didn't hold | partly accepted | `state()` opens no database once handed over, and the lookup runs detached so the check stops waiting at 3 s. The rest is done under rulings 5 and 6: keyset pages, the import off Today, `MainAppAskTest` for the timeout |
  | 8 A stale answer could drop the marks | accepted | told is read before asking. Test: `anAnswerFromBeforeTheMainAppWasToldDoesntDropTheMarks` |
  | 9 The main app's tick reads the mark once and can post once more | deferred | `imported()` clears its notifications and the alarm cancels itself. Small window |
  | 10 The tab bar doesn't react to the handover by itself; Back to Time/Reminders skips the guard | done under ruling 3 | the bar and Back react to the mark as it changes |
  | 11 Provider errors cross the binder | accepted | any failure answers null and is logged. Test: `aFailureReadingTheStoreAnswersNothingInsteadOfCrossingTheBinder` |
  | 12 `device_meta` "counted until" may flip between the two apps (shared device id) | deferred, unverified | depends on whether the server echoes a device's own changes |
- **Not reviewed:** the review fixes themselves (commits after cf056e7f).
- **Not run**: `loop gate android` and adb/emulator (both need approval, refused to this worker). So nothing was
  checked on the Windows emulator: one slot giving one notification with both apps installed, and the main app's
  screens being gone after the import. Not checked against the plan text either: the web repo's p2b plan (Task 4)
  couldn't be read here (`gh api` refused, no `docs/vendor/` copy). The issue, #13 and #15 were read.
- ~~With an old main app the wellbeing app shows no reminders~~: reversed by ruling 2 (fail open, duplicates instead).
- ~~Review finding 2 (sync gap)~~: done under ruling 1 above.
- **For the owner (cost):** the reinstall fix asks the main app on every wellbeing reminder check, so its process is
  started each time, permanently. After the handover it answers without opening its database. The alternative is to
  stop asking once told, which brings back two notifications per slot after a main-app reinstall.
- Tried this run as CLAUDE.md and the skill write them: `../pipeline/bin/loop gate android` and `~/bin/winemu`. Both
  were refused.
## Reminders: repair the UTC zone on existing installs, both apps (feat/issue-20 from develop b2387b2e, 2026-12-06)
- **Existing installs (wellbeing):** a phone that ended onboarding with the starters skipped before #16 never runs
  onboarding's last step again. `Onboarding.zoneIfDone()` (a guess with the lowest stamp, written only when no zone is
  stored) now runs at app start once onboarding is DONE (`AppController.start`, before Home's read) and before every
  reminder check of the 15-minute job (`ScreenTimeService.remindersNow`), so a phone whose app is never opened after
  the update is fixed too. The write calls `changed` (`checkSoon`), which re-arms what was armed in the new zone.
- **Main app:** had the same bug (`startersChosen` wrote the zone only when starters were saved). #17 does not turn
  the main app's reminders off (its `app/` changes are pairing only, as of origin/feat/issue-15 a8b665f9), so it is
  fixed here: a new account's onboarding writes the guess whenever it ends; `beginOnboarding` (every start) and the
  job (through `Onboarding.zoneIfDone`) repeat it once DONE. A joined (PAIRED) phone never guesses: every guess has
  the stamp `0000000000000-0000-<deviceId>`, so between two guesses the higher device id wins, and a joiner's guess
  could replace the zone the account's own phone guessed on every device. Joined phones never guessed before either. That also covers a phone whose device id (`Secrets.DEVICE_ID`, needed to stamp the guess)
  arrives after onboarding ends, which `zoneIfUnset` otherwise skips silently.
- **`self()` null (item 3):** in wellbeing it can't be (`ScreenTimeService.deviceId` makes the id on first use); a
  comment says so and `withoutADeviceIdNoZoneIsGuessed` pins the skip. In the main app it can, and start/job retry.
- **Onboarding's end:** a failed zone guess no longer fails the last step (both apps), since start and the job retry.
- **Tests (failed first, then passed):** `ExistingInstallZoneTest` (start: `upcoming()` moves 13:30Z → 08:00Z;
  armed reminders re-armed after the first zone write, once; the job's check alone; nothing before DONE; a stored
  zone kept; a failed write still opens Home / still ends onboarding; no device id); main app `OnboardingTest`
  (skip → sync → DONE sets the zone; PAIRED never guesses; `zoneIfDone`; failed guess) and `OnboardingFlowTest` (skip everything;
  an existing install at the next start). The job's "zone, then tick" is `zoneThenTick` (below), JVM-tested.
- **Review** (android-reviewer on origin/develop..49624b65): 1 job never repairs (accepted, fixed); 2 main app zone
  waits for a cold start when the device id comes late (accepted, fixed by the job); 3 a failing guess blocks the last
  step (accepted, fixed); 4 PAIRED untested (accepted: checked the merge, a joiner's guess can beat the creator's,
  so PAIRED no longer guesses; test added).
- **Review 2** (android-reviewer on 49624b65..e32e6744):
  | Finding | Label | Why |
  |---|---|---|
  | 1 A join cut off between `acceptCode` and `beginOnboarding(PAIRED)` restarts as ACCOUNT (starters step and zone guess) | rejected here, open for the owner | older than this branch (`Onboarding.record` is unused); needs its own issue |
  | 2 A joined phone on an account with no zone stays on UTC | rejected (deliberate) | the cost of not letting a joiner's guess win; Settings offers "Use this phone's time zone" |
  | 3 The starters-saved branch could still block on a failed guess | accepted, fixed | test extended |
  | 4 The job wiring has no test | rejected then, fixed in the PR #27 follow-up (below) | `zoneThenTick` is a plain function `remindersNow` calls |
  | 5 The job's guess plans no sync round | rejected | lowest stamp; the next round sends it, and the tick right after arms locally |
  | 6 A failed guess at onboarding's end isn't logged | rejected | start and the job retry it and log |
- **PR #27 follow-up (2026-12-07):**
  - **Merged develop** (b7c702cc). The one conflict, wellbeing `AppController.start()` (#22 added
    `started.complete(Unit)`): `started.complete(Unit)` first, then the DONE block (`zoneIfDone`, wrapped and logged, then
    `refreshHome()`). `:app`/`:wellbeing` `testDebugUnitTest` and `lintDebug` passed on the merged tree before any change.
  - **Job wiring tested:** `zoneThenTick` (`reminders/ZoneThenTick.kt`, both apps) is the background check's zone guess,
    then the tick (main app: `Onboarding.zoneIfDone`, new accounts only); `ScreenTimeService.remindersNow` reads, then
    calls it. Tests: wellbeing `ExistingInstallZoneTest` (the job alone arms 13:30 Kolkata; a failed guess still ticks
    and logs), main app `JobZoneTest` (new account arms in Kolkata; PAIRED, before DONE: no guess; a failed guess logs
    and ticks). With the guess line taken out, 2 tests fail in each app (run and seen, then put back).
  - **Owner ruling, joined phones in wellbeing:** no zone guess while sync is on (`zoneFromAccount`, pure Kotlin: this
    phone's stored sync choice). Decided from the choice alone, not the sign-in: a bind to the main app that is slow,
    refused or dead reads as signed out (review 3, finding 1), and sync on while signed out would send the guess up
    at the next sign-in. So it is slightly stricter than "signed in with sync on". The gate is in `SyncedReminders`
    (`synced`), so all four guess sites follow it: onboarding's end, every start, the job, a reminder save. The
    account's zone wins; with none, Settings' existing "Use this phone's time zone" shows (`TabScreens.kt`, while the
    zone differs from the phone's). Test `aSignedInSyncedPhoneNeverWritesAGuess` (fails with the gate taken out).
  - **Review 3** (android-reviewer on 545af20b, without my reasoning):
    | Finding | Label | Why |
    |---|---|---|
    | 1 High: an account that can't be read (bind timeout, dead holder) reads as SignedOut, so a synced phone guesses | accepted, fixed | the rule is the local sync choice (`zoneFromAccount`), tested; no bind |
    | 2 A pre-sign-in guess goes up at first join; after a wiped account `backfill` re-stamps it | open for the owner | same as below; #22's tested behaviour |
    | 3 The account bind adds up to 3 s before the tick / Home's read | accepted, fixed by 1 | the check is a local read now |
    | 4 A synced phone on an account with no zone stays on UTC | for the owner (as ruled) | the ruling's cost; Settings' button is the cue |
    | 5 Check and write in two transactions: sync turned on between them lets one guess out | rejected | a local read now (a window of one write), and the guess keeps the lowest stamp |
  - **Open for the owner:** a guess written *before* sync is turned on still goes up with the first join (#22's
    `backfill`, pinned by `firstJoinQueuesTheHistoryUnderTheServerId`), with the made-up stamp: any zone the account set
    wins over it, but it beats another device's *guess* with a lower device id, and after a wiped account `backfill`
    gives it a fresh stamp. Dropping a guess at first join would change #22's tested behaviour, so it is not done here.
  - **Weak test:** `aFailedZoneWriteStillOpensHome` asserts the "zone not set" log and its cause; main app twin
    `aFailedZoneWriteAtStartStillOpensHomeAndIsLogged` added.
  - Robolectric: the owner approved it (it stays in `:account` only; nothing here needed it).
- **Run:** `:app` and `:wellbeing` `testDebugUnitTest` and `lintDebug` pass (JobZoneTest 4, OnboardingFlowTest 28, 0
  failed). **Not run:** `loop gate android` (needs approval this session can't give), `loop similar` (searched by hand:
  the guess sites above are all), adb. The emulator pass (zone line at 360 dp / largest font / dark / TalkBack,
  `dumpsys alarm` in Asia/Kolkata) is owed and runs with the device passes (#25).
- **Re-check (2026-12-07, a later session at e4f1403a):** items 1-5 of the PR #27 brief read against the code and
  found in place (develop already merged, nothing new on it; #27 MERGEABLE). Every wellbeing `SyncedReminders`
  reachable by a guess has `synced` wired (AppModel's, which the editor's `AndroidTabsData` uses, and the job's).
  Gradle was refused in that session, so tests and lint were not re-run locally; #27's CI at e4f1403a: `build` and
  `emulator` SUCCESS (and at e6805188).
- **Job wiring pinned (2026-12-07, after e6805188):** the gap above (no test caught `remindersNow` going back to a
  bare `reminders.tick()`) is closed by `JobWiringTest` in both apps: it reads `ScreenTimeService.kt` (as
  `PickerTypesTest`; the service needs a Keystore-backed store, so no Robolectric was added) and asserts that
  `remindersNow` returns through `zoneThenTick(` and the service has no `.tick(` of its own.
- **Local run (2026-12-07, at 89b95b12):** `./gradlew --offline :wellbeing:testDebugUnitTest :app:testDebugUnitTest
  :wellbeing:lintDebug :app:lintDebug`: BUILD SUCCESSFUL. `JobWiringTest` 2/2 in each app, `ExistingInstallZoneTest`
  11/11, 0 skipped. Mutation: `remindersNow` changed to `return reminders.tick()` in both apps → `JobWiringTest`
  2 of 2 failed in each app (BUILD FAILED), then restored. **Still not run:** `loop gate android`, `loop similar`, adb
  and the emulator pass (owed, with the device passes, #25).
- **Second develop merge (2026-12-07):** develop gained #26 (wellbeing website, docs and `wellbeing/site/` only); the
  only conflicts were this file and CLAUDE.md (both entries kept). No app code changed in the merge. On the merged
  tree (e4cf7574): `./gradlew --offline :wellbeing:testDebugUnitTest :app:testDebugUnitTest :wellbeing:lintDebug
  :app:lintDebug`: BUILD SUCCESSFUL; `ExistingInstallZoneTest` 11/11, `JobZoneTest` 4/4, `JobWiringTest` 2/2 in each
  app, 0 skipped. Items 1-5 of the PR #27 brief re-read against the code and in place. **Still not run:** `loop gate
  android`, `loop similar`, adb and the emulator pass (owed, with the device passes, #25).
- **Re-checks (2026-12-07, at 21cc7591, b50b004a, 846a862a and 713567a1):** origin/develop still 48015a6a, already merged;
  items 1-5 of the PR #27 brief in place, nothing to change; the stale "#17 merges without conflicts" line is gone
  from both files. Each time `./gradlew --offline :wellbeing:testDebugUnitTest :app:testDebugUnitTest
  :wellbeing:lintDebug :app:lintDebug`: BUILD SUCCESSFUL, no failed or erroring suite (`JobWiringTest` 2/2 each app,
  `ExistingInstallZoneTest`, `JobZoneTest` green). Still not run: `loop gate android`, `loop similar`, adb, the
  emulator pass (#25).

## Wellbeing: marketing website, not published (feat/issue-21 from develop 3efa9aa6, 2026-12-06)
- **What:** `wellbeing/site/` (`build.py`, `src/site.css`, `src/site.js`, `src/icon.svg`, `legal/PRIVACY.md`,
  `README.md`) and `scripts/publish-wellbeing-site.sh`, built like My Battery's site (same shell, tiny markdown,
  checks, contrast test) in the app's Classic palette. Pages: home, `/privacy/`, `/support/` (with `#delete`), 404.
  No terms, press or credits pages (not asked for). `DOMAIN` in `build.py` is the one address value.
- **Why there:** the repo holds two apps, so the source sits with the app (`wellbeing/site/`) and the script is named
  for it (`publish-wellbeing-site.sh`), leaving `publish-site` free for the main app.
- **Sources for the privacy page:** the wellbeing code on develop (manifest, `EverydaySync`, `HttpEverydayApi`,
  `Retention`, `Own`, `AccountSettings`, `Nav.Everyday` copy, Settings screen) and the web repo's security and sync
  docs (the "Everyday data" section and the sync rules on store links and on unlinking), read without writing
  anything from that repo into this one. Key facts: sync data is readable by the server (not end-to-end encrypted;
  the page says so); HTTPS only; the phone's database is SQLCipher with a Keystore-wrapped key, no Android backup;
  13 months for usage hours, sessions and reminder events (settings, reminders, app and device records don't age);
  presence only in server memory, 10 minutes. The page makes no claim about encryption at rest on the server: the
  owner can add one once the deployment provides it.
- **Claims written for the release:** listed, each with its issue, the copy it backs and how to check it, in
  `wellbeing/site/README.md` **Before publishing**; the publish script refuses to run without `LAUNCH_CHECKLIST=done`.
  Phone delete-everything and the erase on an unlink from elsewhere (android #24), release `SERVER_URL` and
  `ACCOUNTS_URL` (empty in `wellbeing/build.gradle.kts` `release`), the web app at `/app/`. Windows (desktop #33) is no
  longer claimed: the delete and erase lines name the web app and the phone only, because the desktop erase is in open
  PRs (#32, #35), not on its `develop`. The desktop code itself was not readable from this session (`gh api` and code
  search refused), so that is judged from the PR list, not the code.
  For the owner (policy, not code): account deletion by email, "not made for children under 13", "we use it only to
  run My Digital Wellbeing", and whether `hello@onelifestack.com` is the address to show; "free" (the site now says
  only "No ads").
- **PR #26 review fixes (2026-12-07):** the checklist above; `WEB_APP = ""` (the hero's main button reads "Web app:
  coming soon"); the hero shows in a static render: motion only behind `.motion` (set by `site.js`), no start state
  with zero opacity or width, the bars no longer paused at their start while the card is off screen (at 360 px it
  is), the scroll reveal only shifts; the contrast check reads the tokens from `site.css`, checks controls and the
  focus ring at 3:1, and fails on `--border` used for text or a control (the ghost button now uses a new `--control`,
  #64748B light / #94A3B8 dark, by hand 4.8:1 and 7.4:1 on the page); "Free" removed; `shots/README.md` lists the
  screenshot names and the build names the missing ones; `dist/` and `.publish/` git-ignored. The FAQ's `details`
  keep `--border` (its summary text identifies the control).
  Review (android-reviewer on 797401a0..the fix commit, without my reasoning; it found nothing blocking and, by
  hand, every contrast pair passing):
  | Finding | Label | Done |
  |---|---|---|
  | Medium: delete copy names only the phone, but setting `WINDOWS_URL` early would leave a synced PC's copy unsaid | accepted | the Windows checklist line: `WINDOWS_URL` only with #33's installer, then add Windows back |
  | Medium: Windows claims not tied to #33 (surfaces card, FAQ, privacy "desktop app counts") not on the list | accepted | named in the same line, with "say coming" if no Windows app at launch |
  | Low/Medium: `DOMAIN` and the policy's owner items not on the list | accepted | two checklist lines |
  | Low: the Windows line couldn't be ticked as written | accepted | reworded as a tickable condition |
  | Low: a missing dark block would re-check light colours silently | accepted | the build fails then; README says `CONTRAST` is still a list of pairs |
  | Low: `.motion` after first paint can jump the hero and on-screen reveals | accepted in part | reveal skips what is on screen at load; the hero's 14 px rise stays (CSP forbids the inline script that would avoid it) |
  | Low: the decorative notification at 360 px with large text may wrap | not fixed | not new; needs a render |
  **Not run:** the build (`python wellbeing/site/build.py`, `python -c` and `node -e` all refused; only
  `python --version` ran), so the new contrast code and the motion change are desk-checked only, never executed or
  rendered; no 360 px render; `loop gate` (no app code changed).
- **Review** (android-reviewer on the first version of this diff, before the squash, without my reasoning):
  | Finding | Label | Done |
  |---|---|---|
  | High: "a reminder shows on the device you are using, and only once" (home, privacy); the phone has no presence routing and its ping never says which reminder fired | accepted | both lines rewritten: other devices' time counts towards screen-use reminders (backed by `ReminderRunner`) |
  | Medium: "Each reminder has Done, Snooze 10 min and Skip"; Done only when a reminder counts it | accepted | reworded |
  | Low: three starters named, the app has four (walk on, eyes off) | accepted | four, with which are on |
  | Low: "nothing is sent while sync is off"; sign-in and the switch talk to the server (phone model name) | accepted | "no screen time or reminders"; the sign-in paragraph says what is sent |
  | Low: delete "clears every device"; a device with sync off keeps its copy | accepted | said |
  | Low: "stays until 13 months old" contradicts the retention list | accepted | reworded |
  | Low: "cannot see your other installed packages"; WAKE_LOCK missing; change notice "in the app" | accepted | dropped, added, "on this page" |
  | Medium: STATUS named the private repo's commit, paths and a server weakness | accepted | this section reworded |
  | Medium: touch targets (footer, crumbs, brand, nav width) under 44 px | accepted | min-height/min-width 44 px |
  | Low: `role="text"` invalid ARIA | accepted | plain `span.btn.soon` |
  | Low: CSS read without an encoding; CRLF in CNAME/robots/manifest on Windows; transparent Apple touch icon; fixed 18 px body | accepted | fixed |
  | Low: the hero's notification card may cover "Sample data" at 360 px | accepted, unverified | more room below the card on narrow screens; needs a render |
  | Medium: `/app/` 404s on Pages | owner | the issue asks for the `/app/` placeholder; listed above (5) |
  | Low: `DAY` in the sitemap and © makes every day's build differ | rejected | same as My Battery's and Pocketful's builds |
  | Low: publish script `pull ‖ true`, no clean-tree check, `python3` on Git Bash | rejected | same as the sibling scripts; the owner runs it at launch |
  | Re-review of the fixes | not run | — |
- **Not run (refused to this session, nothing worked around):** `python wellbeing/site/build.py` and
  `python -m py_compile` (both need approval), so **the site has never been built**: no link, alt, anchor or contrast
  check has run, and there are no page screenshots for the PR. `adb` (refused), so **no app screenshots**: the gallery
  appears once PNGs are put in `wellbeing/site/shots/` (README). Copying the Inter font from My Battery was refused, so
  the site uses system fonts. `loop gate` not tried (refused in every earlier session; no app code changed). The
  publish script was never run, no `-site` repo, Pages or DNS was touched, nothing pushed.
- **To check by the owner (or a session allowed to run Python):** `python3 wellbeing/site/build.py` must exit 0 and
  print `site built: 4 pages; 0 screenshots (to add in wellbeing/site/shots/: 01-home.png, …)`; then preview at
  360 px, light and dark, with and without JS, and capture the pages for the PR.
- **Re-check of the six #26 items (2026-12-07, later session):** all six read as done in the code at 24a808b2
  (checklist in the site README, `WEB_APP = ""`, motion only behind `.motion`, contrast from `site.css` with
  `--border` guarded, "No ads", gallery skipped with `shots/README.md`); no change needed. Desktop claim: the local
  onelifestack-desktop checkout is on `develop` (not fetched: git and `gh api` refused) and a search of its source finds
  no delete-all, erase or unlink code, which backs the web-and-phone-only wording. Still not run: the build
  (`python wellbeing/site/build.py` needs approval); the contrast code is desk-checked (every pair by hand passes).

## Wellbeing: reminder zone when the starters are skipped (feat/issue-16 from develop 975ec929, 2026-12-06)
- **Bug (7T):** "Skip for now" at "Pick some reminders" left the reminder zone at "UTC", so a 13:30 reminder in
  Asia/Kolkata was armed at 19:00 there. `Onboarding` now sets the phone's zone (made-up, lowest stamp) whenever it
  ends, before DONE is stored. `SyncedReminders.save(.., phoneZone)` fills it in on the first save if none is stored.
  (Existing installs: #16 alone left them on UTC until a reminder save; feat/issue-20 repairs them at start and in
  the job, and fixes the main app's twin.)
  The Reminders screen shows "Reminder times follow <zone>." from the same snapshot the engine and "Next at" use.
- **Tests:** `SkippedStartersZoneTest` (the armed instant is 08:00Z for 13:30 Kolkata) failed first, then passed.
  `OnboardingStepsTest` pinned "skipped stores no zone" (the bug); that assertion is reversed.
- **Base:** develop, not feat/issue-15. PR #17 changes none of these files (`AppController`, `AppModel` and
  `OnboardingTest` were left alone on purpose).
- **Review** (android-reviewer on 975ec929..ee983e97):
  | Finding | Label | Why |
  |---|---|---|
  | 1 A phone already onboarded without a zone stays UTC until a reminder save | rejected by the worker, open for the owner | app unreleased; healing at start means editing #17's `AppController`/`AppModel`; the screen shows "(not chosen yet)" and Settings fixes it. The 7T that found this keeps its 13:30 reminder on UTC until a reminder is saved or toggled, or Settings' button is used |
  | 2 The healing save moves existing clock reminders without a note | rejected | same: unreleased, debug builds only |
  | 3 No test covers `AndroidTabsData` passing `phoneZone()` | rejected | moving it into `TabsController` changes `TabsData`, which #17's test fake implements |
  | 4 `snapshot()` and `upcoming()` are separate reads | rejected | can't diverge while sync is off |
  | 5 An unreadable stored zone isn't replaced by a save | rejected | deliberate (issue #4 review) |
  | 6 Say where to change the zone | rejected | tried "You can change it in Settings.", then dropped: Settings offers the change only when the zone differs from the phone's, so the line would usually be false |
- **Main app twin:** `app/.../onboarding/Onboarding.kt` `startersChosen` has the same `if (on != null)` zone write.
  Not fixed here (out of scope); fixed in feat/issue-20.
- **Run:** `:wellbeing:testDebugUnitTest`, `lintDebug`, `assembleDebug` pass. **Not run:** `loop gate`, `loop similar`
  (both refused to the worker), the emulator check with Asia/Kolkata (adb refused).

## Phase 1b: PR #10 review fixes (feat/issue-11 on top of feat/issue-9 b73a75e, 2026-12-05)
feat/issue-11 is a fast-forward of feat/issue-9 plus these commits, so it can update PR #10 as it is. The worker
pushes; nothing was pushed from here.
- **1 Keystore on the main thread:** building `TokenHolder` reads nothing. `state` is SignedOut until the first read
  off main: `load()`, which `ScreenTimeService` starts on `Dispatchers.IO`, or any token asked for. `AccountClient`
  reads its own sign-in through `load()`. Test: `buildingTheHolderReadsNothing`.
- **2 Refresh cool-down:** after an `IOException`, 429 or 5xx, nothing more is sent for 30 s, doubling up to 8 min.
  Inside that window a token with time left is still handed out; otherwise the call fails fast as offline. Success,
  a refusal or a new sign-in resets it. Tests: `aFailedRefreshCoolsDownBeforeTheNextTry`,
  `insideTheCoolDownATokenWithTimeLeftIsStillHandedOut`.
- **3 Screen race:** `browserReturned` marks the sign-in screen busy at once (compare-and-set). `onStart` stops a wait
  only when the screen isn't busy (`update {}`). A tap while busy is ignored, and a stray redirect restores the screen.
- **4 Failed store after rotation:** the holder drops the sign-in and returns null instead of throwing. A 401 then
  means "Sign in again" when the root is kept, not only while a token is stored. Tests:
  `aFailedStoreAfterRotationSignsOutInsteadOfThrowing`, `aRotatedTokenThatCantBeStoredEndsAsA401` (through `Http`),
  `aSignInDroppedMidCallGoesToSignInAgain`.
- **5 Writes outside the lock:** `TokenLock` (the holder's refresh mutex). It covers `TokenHolder.store`,
  `SignIn.complete`, `AccountFlows.keep` (its read and write as one step), `signedInAgain`, `joinedByPairing`,
  `unlinked`, `finish`'s wipe, `AppController.signedOut`, sign-out, forget, the `SecretsLost` wipe and the sync job's
  wipe. `AppModel` passes the holder. A refresh answer that lands after an unlocked wipe isn't stored.
- **6 Comment:** `SignIn.complete` now says the redirect isn't kept: after a network failure the person signs in again.
- **7 TTL:** a pending request lives 15 minutes. An expired one, or one from the first build without a time, is
  refused with `expired` ("out of date, sign in again") and no code is traded.
- **Review of these fixes** (android-reviewer on b73a75e..8c52bcc, without my reasoning):
  | Finding | Label | Done |
  |---|---|---|
  | 1 A 401 in a claim/approve cancels its own job, then the lock wait threw: the spinner stayed | accepted | test first (`a401InAClaimWhileARefreshHoldsTheLockStillGoesToSignInAgain`): the removal runs `NonCancellable` |
  | 2 A late 401 (root kept) reset the busy sign-in screen | accepted | test first (`aLate401LeavesTheExchangeUnderWayAlone`): `signedOut` waits out a redirect being handled |
  | 3 Unlocked wipes could race a refresh's store | accepted | `unlinked`, `finish`, `removedHere` (Devices → unlink this phone), the `SecretsLost` and the sync job's wipes take the lock. Still unlocked: `Session.start`'s wipe of a lost key and `joinedByPairing`'s pre-clear (inside its own lock) |
  | 5 `keep` wrote an older access token over a refreshed one | accepted | test first (`keepingTheAccountLeavesANewerRefreshedTokenAlone`): a browser sign-in's tokens stay the holder's |
  | 6 Inside a cool-down an ended session is said as "can't reach" | accepted as a trade-off | KDoc on `renew` |
  | 7 A redirect delivered twice was exchanged twice | accepted | test first (`aRedirectDeliveredTwiceIsExchangedOnce`) |
  | 4 `load()` can publish SignedIn just after a sign-out (until the next read; binder `state()` had it already) | deferred | follow-up |
- **Ran here:** `:account:testDebugUnitTest :app:testDebugUnitTest --rerun-tasks` → BUILD SUCCESSFUL. `:account` ran 51
  tests (SignIn and AccountClient under Robolectric) with 0 failed; the app ran 501 with 0 failed and 1 skipped (the
  `OnboardingTest` skip that was already there). Then `:account:testDebugUnitTest :app:testDebugUnitTest
  :app:compileDebugAndroidTestKotlin :app:lintDebug :account:lintDebug :app:assembleRelease` → BUILD SUCCESSFUL (lint:
  no errors; warnings not compared). **Red first:** the four follow-up tests were seen failing before their fix. The
  first batch's account tests were red only as compile errors, and the first batch's app tests were never run before
  their fix. **Not run:** `loop gate` (needed approval, refused here), any emulator or phone run.
- **Not reviewed:** the last two commits (the follow-up fixes and these cleanups) came after the reviewer's range.

## Phase 1b: sign in through accounts, once per phone (feat/issue-9, 2026-12-05)
Branched from `develop` (6a438d6). Follows the web repo's plan `2026-12-04-p1b-android-account.md` and the accounts
spec (sections 4.1, 8), read from the git-ignored `docs/vendor/` copy.
- **New `:account` module** (library, shared by the OneLifeStack apps): `SignIn` (authorization code + PKCE S256 by
  hand, public client `ols-android`, redirect `com.onelifestack.app:/oauth2redirect`, `device_name` on the authorize
  request; the pending state and verifier are kept in Secrets so a redirect still completes after process death),
  `Discovery` (`/.well-known/openid-configuration`, issuer checked), `HttpTokenEndpoint`, `TokenHolder` (one per
  process; refreshes serialised under a mutex, the rotated refresh token stored in the same write as the access token;
  only a refusal signs out, a network failure keeps every token; sign out calls `DELETE /api/auth/session` first),
  `AccountService` / `AccountClient` (AIDL, guarded by the signature permission `com.onelifestack.permission.ACCOUNT`
  and a per-call signature check: other OneLifeStack apps borrow this phone's account, or sign in themselves when the
  app isn't installed). `Secrets` / `SecretStore` moved there (typealiases keep the app's old names).
- **App:** Welcome has one "Sign in" button (new accounts are made on the sign-in page); the browser opens as a Custom
  Tab where it can; `SignInRedirectActivity` forwards the redirect to `MainActivity`. A new account gets its recovery
  code here; an existing one asks for its code; "Sign in again" checks it's the same account and re-binds the device
  (another account: refused, that sign-in ended). `Http` takes bearers from the holder (fresh before a call; one retry
  after a 401). `BuildConfig.ACCOUNTS_URL`: debug from the Gradle property `olsAccountsUrl` (https or empty; set it in
  `~/.gradle/gradle.properties`, never in the repo), release empty. `:account` declares `<queries>` for
  `com.onelifestack.app` (Android 11+ package visibility; not a permission).
- **Removed:** email/password sign-up and sign-in (`POST /api/auth/register`, the deprecated `POST /api/auth/token`)
  and pairing-for-sign-in (the Welcome option, the code and Finishing screens). Approving another device from the
  Devices tab stays.
- **Tests:** `:account` 36 (SignIn, HttpTokenEndpoint, TokenHolder incl. one refresh in flight and rotation,
  AccountClient over a Robolectric bound service); app `HttpBearerTest`, browser sign-in tests in
  `AppControllerTest` (opens and waits, no browser, declined, refused, stale, offline, other account, same account,
  cold-start redirect, Back ends the sign-in); the existing flows now sign in through `FakeBrowser`.
- **Review** (android-reviewer on 6a438d6..0cd3f32, without my reasoning):
  | Finding | Label | Done |
  |---|---|---|
  | 1 A caller cancelled mid-refresh (Back, tab change, stopped job) loses the rotated refresh token, so the next refresh reuses the old one and the server ends the sign-in | accepted | test first (`aCallerCancelledMidRefreshStillKeepsTheRotatedToken`), refresh + store under `NonCancellable`; the code exchange too |
  | 2 Any 400/401 from the token endpoint (a bad request, a proxy page) signed out | accepted | test first (`onlyInvalidGrantRefusesARefresh`): only `invalid_grant` refuses a refresh; the rest keep the tokens |
  | 3 Any link or app opening `com.onelifestack.app:` put a signed-in phone on "Sign in again" | accepted | test first (`aRedirectWithNothingPendingChangesNothing`): a redirect with no pending request is ignored before the screen changes |
  | 4 The redirect re-delivered after process death or from Recents | accepted | covered by 3; also not taken when `savedInstanceState != null` or launched from history |
  | 5 The accounts issuer hostname added to the public repo (debug `ACCOUNTS_URL`) | accepted | now the `olsAccountsUrl` Gradle property (test: `everyBuildsAccountsUrlIsHttpsOrEmptyAndNotInTheRepo`). **The literal is still in this branch's history (914d392)**: interactive rebase isn't available to the worker; squash on merge, or rewrite before pushing |
  | 10 A lost Keystore key in the holder escaped the binder thread (main app crash) | accepted | test first (`aLostKeyInTheHolderIsARuntimeErrorForTheCaller`): a runtime error for the caller |
  | 6 tokens kept with no root after leaving the code step by process death; 7 the app's own token writes skip the holder (no lock, no notify); 8 a late DELETE from Back can wipe a newer sign-in; 9 an unfixed 401 signs out locally; 11 the launch emit can be dropped on a recreate (the button recovers); 12 Keystore reads on the main thread at holder init; 13 copy (`SignIn.cancel` doc, `KEY_MISMATCH`, "open another device") | minor, deferred | listed for a follow-up |
- **New test dependency:** Robolectric 4.16 (test only; needs the owner's yes). AppAuth / androidx.browser /
  MockWebServer weren't used (not in the offline cache; new deps need the owner).
- **Ran here:** `:app:testDebugUnitTest :account:testDebugUnitTest :app:compileDebugAndroidTestKotlin
  :app:verifyDebugPermissions :app:lintDebug :account:lintDebug :app:assembleRelease` → BUILD SUCCESSFUL (lint: only
  the warnings that were already there). **Not run:** `loop gate` (refused to the worker), any emulator or phone run
  (adb needed approval).
- **Waiting for the owner:** the device pass needs an account on the accounts server (workers never sign up) and
  `olsAccountsUrl` set. Steps: Sign in → the accounts page → back in the app → recovery code → Home; Sign out ends
  the server session; **and** kill the app's process while the browser is open, then finish signing in (the redirect
  must still complete). "Use without an account" (in the plan) doesn't exist in this app, so it wasn't built.
  Robolectric. Release `ACCOUNTS_URL`. The hostname in history (above).
- **Deferred minors:** review 6–9, 11–13 above; `TabScreens.kt` "Add a device" copy still names "Sign in with another
  device" on the new device (true for the web, no longer for this app); a borrowing app still needs its own
  `uses-permission` for `com.onelifestack.permission.ACCOUNT`.

## Screen time: one app row per app name (feat/issue-7, 2026-12-04)
Branched from `develop` (b6c11c1). Web parity with onelifestack-app `fix/st-small-three` (seen in the real-device E2E
on 4 Dec: the desktop records one product's programs apart, and the phone and the PC have two ids for one app). Not
compared with the web's source: the vendored copy isn't in this worktree, so this follows the issue's rules.
- `Insights.appKey(appId, meta)`: the name, trimmed and lowercased; no name (or blank): the id.
  `Insights.sameApp(appId, apps)`: every id with that key.
- `Insights.appRows` (Home "Most used", Screen time "Apps"): one row per key, summing every id; the row's id is the
  one with the most minutes (ties: the smallest id), its name and category that id's; devices the union; the trend
  sums the key too. The device and category filters still apply per hour record, before grouping.
- The app's page (`TabsController.openApp` → `Insights.appWeek(…, appIds)`): its week, devices and peak cover every
  id of the app.
- `Own.setCategory`: a picked category goes to every id of the app, each keeping its own name. No Android screen
  picks a category yet, so this only matters once one does.
- Device chips' names: no Android change (device_meta's name follows the account's, web side).
- **Tests first:** `InsightsTest` (appKey/sameApp, one row per name, tie, filters before grouping, the app's page),
  `OwnTest.aPickedCategoryGoesToEveryIdOfTheSameApp`, `TabsControllerTest.oneAppOnThePhoneAndThePcIsOneRowAndOnePage`.
- **Review** (android-reviewer on b6c11c1..17a0f26, without my reasoning):
  | Finding | Label | Done |
  |---|---|---|
  | 1 An id with hours but no `app_meta` (key: its id) is summed in a row whose id is another, but the page (`sameApp` over `app_meta` only) missed it | accepted | test first, then `sameApp(…, seen)` also takes the ids of the hours and sessions read |
  | 1b An id with no meta keeps its case, names are lowercased | rejected | the issue's rule ("no name: its id") |
  | 2 A category pick re-stamps every sibling's record with this phone's copy of its name (whole-record LWW), and apps that only share a common name ("Settings", "Camera") share a category | owner | the issue's rule; no Android screen picks a category yet. Same as the web's if the web writes whole `app_meta` records (not compared) |
  | 3 Under the Time screen's category filter, the row's minutes can be less than the page's (the page ignores the filters) | owner | the issue's rule (page covers every id); the page ignored the device filter before too |
  | Tests: grouped LAST_WEEK trend; distinct increasing stamps; unverified web-test citation; a lost space | accepted | added / reworded / fixed |
- **Ran here:** `testDebugUnitTest` (all pass, 0 failures; InsightsTest 23/23, OwnTest 2/2, TabsControllerTest 14/14),
  `lintDebug` (pass, 6 warnings that were already there, none in these files), `assembleRelease` (pass).
  **Not run:** `loop gate` (refused to the worker), any emulator or phone run.

## Time zone guess loses to a zone synced in later (feat/issue-4, 2026-12-03)
Branched from `develop` (76fbbf5). As web onelifestack-app#776. Nothing pushed, signed or uploaded from here.
- **Bug:** `SyncedReminders.zoneIfUnset` (onboarding's guess of this phone's zone) stamped a real, current HLC. Run
  before the first sync round on an account where another device set a zone earlier, the guess's newer stamp won the
  field merge everywhere and overwrote the account's zone.
- **Fix:** `Own.settings(..., madeUp = true)` stamps the lowest HLC `0000000000000-0000-<deviceId>` (`Own.madeUpHlc`,
  the stamp already used for made-up `app_meta`). `zoneIfUnset` uses it; Settings' "Use this phone's time zone"
  (`AndroidTabsData`) keeps a real stamp. The guess still fills an empty account and is still sent.
- **Tests first** (`SyncedRemindersTest`, failed before the fix: `expected Asia/Kolkata but was Europe/Berlin`, and
  stamp `1764…` instead of `0000…`): a guess at a 2025 clock, then phone2's `1700000000000-0000-phone2` Asia/Kolkata
  merged in → Asia/Kolkata; a guess on an empty account → set, queued with the lowest stamp.
- **Similar pattern** (by hand; `loop similar` refused to the worker): the only other automatic settings/reminder write
  is the onboarding starters (`put`), a choice the person made, so left real-stamped.
- **Review** (android-reviewer on 76fbbf5..b0fbe39, without my reasoning):
  | Finding | Label | Done |
  |---|---|---|
  | 1 A stored zone this phone can't read (`timezoneSet` false) was replaced by the guess on this phone only, phones then disagree | accepted | test first (failed), then a guess only fills an absent field (`Own.settings` `madeUp`, `zoneIfUnset` checks the stored field) |
  | 2 Two guesses are settled by device id (both lowest stamp), not by time | rejected | same as the web's made-up stamp; not a regression |
  | 3 A guess can't be turned into a choice when it equals the phone's zone; Settings no longer says "(not chosen yet)" | owner | UX, left for the owner (web wording not compared) |
  | 4 "Settings keeps a real stamp" untested | accepted | `aChosenZoneAfterAGuessIsRealStamped` (via `Own.settings` as `AndroidTabsData` calls it) |
- **Ran here:** `testDebugUnitTest` (all pass, 0 failures; SyncedRemindersTest 9/9), `lintDebug` (pass). **Not run:**
  `loop gate` and `loop similar` (refused to the worker), any emulator or phone run. CI `android.yml` is the gate.

## Reminder editor: set times aren't cut by active hours (mirror of app#775, feat/issue-3, 2026-12-03)
Branched from `develop` (76fbbf5). Found in the real-device E2E on 2026-12-03: a new reminder's hours default to
09:00–18:00, so "At set times" at 21:50 saved without a warning and never fired ("Nothing more today").

**Fix (as the web's app#776):** "At set times" hides From/Until, doesn't check them, and saves `from = until = "00:00"`
(all day) (`ReminderForm.setTimes`, `toReminder`). The editor's save is diffed against `ReminderForm.saved(id)` (the
values on the account, not the all-day form), so an old set-times reminder with narrow hours, opened and saved, sends
exactly `from`/`until` and is widened; still changed fields only. Every N minutes and screen use keep their hours. No
engine change (`Schedule.inActive` already treats from == until as all day).

Tests first (failed to compile without `saved`, then pass): `TabModelsTest` set times 21:50 → body `00:00`/`00:00`;
hidden fields unchecked; an old 09:00–18:00 set-times reminder sends exactly `from`/`until`; every 60 / screen use keep
their hours. `TabsControllerTest`: the editor's save of that old reminder; switching every-60 10:00–17:00 to set times
sends `trigger`, `from`, `until` (review minor 1).

| Where | What | Result |
|---|---|---|
| Owner's PC (worker) | `./gradlew testDebugUnitTest lint --max-workers=2` | `BUILD SUCCESSFUL in 42s`, 0 failures (TabsControllerTest 13 run, 0 skipped) |
| Owner's PC (worker) | `loop gate`, emulator, phone, Compose screen at 360 dp / large font / dark | **not run** |
| CI (`android.yml`) on the PR | build + emulator jobs | **pending** (if the `pull_request` run doesn't start: `gh workflow run android.yml --ref feat/issue-3`) |

Review (`android-reviewer`, diff only): no bugs. Minor 1 (switch-to-set-times test) **accepted**, added. Minor 3 (a
reminder saved as set times then switched to Every N reopens at 00:00–00:00, all day, visible with its hint)
**rejected**: the fields and hint show it, as the web. Minor 4 (`remember`, not `rememberSaveable`, for the form) is
older than this diff. **For the owner (minor 2):** existing set-times reminders saved with narrow hours stay narrow
(times outside still don't fire, the list still shows the hours) until each is opened and saved; no migration was asked.

## Reminder proof on the emulator (CI) + PR #21 review minors (feat/issue-1, 2026-12-02)
Branched from `develop` (1aa7af5). One PR; the worker pushes and opens it. Nothing pushed, signed or uploaded from here.

**Pipeline state: not done until CI's emulator job passes.** The new instrumented test was **compiled only, never
run**: adb and the emulator are refused to the worker on the owner's PC, so CI (`.github/workflows/android.yml`,
`emulator` job, API 34 google_apis x86_64) is its first run. When this was written CI had not run (nothing pushed).
`loop gate android` was tried once and **refused by this session's permissions** (`../pipeline/bin/loop` and
`python <pipeline>/bin/loop`). No device smoke pass.

**The proof counts only as "ReminderProofTest: 5 run, 0 skipped, 0 failed"** in the emulator job's report, not just a
green job: the test skips itself (assumeTrue) where the app holds an account, which a fresh CI emulator never does.

### What ran where
| Where | What | Result |
|---|---|---|
| Owner's PC (worker) | `./gradlew testDebugUnitTest lint assembleRelease assembleDebug assembleDebugAndroidTest --max-workers=2 --offline` (at 36f0604, the last code commit) | `BUILD SUCCESSFUL in 4m 7s`, no failing unit test; the debug and test APKs CI installs build and package |
| Owner's PC (worker) | `connectedDebugAndroidTest`, zipalign, `loop gate`, emulator, phone | **not run** (refused / not available to the worker) |
| CI (GitHub-hosted, on the PR) | build job + emulator job (`connectedDebugAndroidTest`, runs `ReminderProofTest` and the older `LaunchTest`, `SecretStoreTest`) | **pending**: read the PR's checks and the test report |

### 1. `ReminderProofTest` (app/src/androidTest, new)
A clock reminder due now (at the current UTC minute; the account zone is UTC with no settings record) goes through the
real `ReminderRunner` inside `ScreenTimeService`; the real notification is posted (POST_NOTIFICATIONS granted through
UiAutomation, no new dependency); its **Done** action's PendingIntent is sent, so the real `ReminderActionReceiver`
records it; the encrypted Room store then holds a `reminder_event` `done` for that slot from this device, and the change
is in the outbox (queued for sync); the notification goes and another check shows nothing. Also: **Skip** writes
`skipped`; a slot already **fired elsewhere** posts nothing, both as a synced `fired` event from another device and as
another device's presence ping (`fired` key) served by the fake server; an unknown action is ignored.
- No network: `ScreenTimeService.installForTest(context, secrets, server, planSync)` (new, `@VisibleForTesting`)
  installs the process's service over a fake `ServerApi` (presence from memory; anything else throws) and counts sync
  rounds instead of enqueueing the sync-soon job; `setUp` cancels all WorkManager work so no job ticks meanwhile.
- Secrets are a throwaway prefs file and Keystore alias. The local database, alarm and jobs are the app's own, so the
  test **skips itself (assumeTrue) when the app's real secrets hold an account** (a signed-in debug build run from the
  IDE); `tearDown` wipes the test's database and alarm.
- Its engine inputs are pinned on the JVM too (`ReminderRunnerTest`: the at-list clock reminder is due with Done; the
  peer's `fired` ping keeps it off the phone).

### 2. PR #21 review minors
| # | Fix | Test, red first? |
|---|---|---|
| 1 | `ReminderRunner.tick`: the `fired` announces run side by side in one `coroutineScope` under one 3 s `withTimeout`; `changed()` still after them | `ReminderRunnerTest.threeDueSlotsWithAHangingAnnounceFinishInAboutThreeSeconds` (3 due, announce hangs 60 s: done in 3.0–3.5 s virtual, all 3 started before `changed()`, which runs once). **Red before: "took 9000 ms"** |
| 2 | App lock: `AppModel.lockHeld` keeps the activity's gate; `AppLock.onStart`/`afterRead` take it as `held`. Held locked stays locked (the confirm's result comes back to the new activity, no second prompt); held covered (recreated during the Keystore read) stays covered, then locks **and asks**; a setting read off still opens. Scope: the ViewModel outlives the activity only on a config change (rotation, theme, font) — that is the bypass (onStop had stamped `stoppedAt` when the confirm came up); a full recreate drops the ViewModel and with it `unlockedAt`, which asks anyway | `AppLockTest` +2: recreated under the confirm stays locked without a second prompt (and the old path opened); recreated during the read locks and asks; lock off opens. Red first: compile (no `held`). Activity glue not device-tested |
| 3 | Editor (and the list's switch) saved after another device deleted the reminder: `SyncedReminders.save` returns false and writes nothing when an edit (`before` set) reaches a `deleted` record; the list says "This reminder was deleted on another device." instead of "Saved." A starter added again (no `before`) still restores it. The wording is the task's quote of the web; **not compared with the web's source** (no vendored copy reachable from this worktree); the full stop matches the list's other notes | `SyncedRemindersTest` +1, `TabsControllerTest` +1. Red first: compile (`save` returned Unit) |

### Review (android-reviewer on develop..2b0c030, without my reasoning)
Nothing found that should fail or flake on CI's emulator. Labelled:
- Medium, **accepted, fixed**: the test replaces the app's real database/alarm/jobs while its comment said otherwise → comment corrected, `assumeTrue` guard when the app holds an account.
- Low, **accepted, fixed**: a recreate during the read (the first version of fix 2) showed the locked page without the prompt → the held-gate design above; test asserts the prompt.
- Low, **accepted, fixed**: the unknown-action test could end while the receiver still ran → waits for the notification to go.
- Nit, **accepted, fixed**: `AppModel` comment said "not a config change"; it is exactly the config-change case.
- Nit, **note only**: with several due together, peers see whichever `fired` ping lands last (presence keeps one per device; before, the last sent). Not a regression.

### Re-review (android-reviewer on 2b0c030..36f0604, without my reasoning)
No bug in the new commits. It traced the gate through fresh start, confirm OK, confirm cancelled, rotation under the
confirm, rotation during the read and setting off, and each ended correctly. Labelled:
- Medium, **pre-existing, not fixed here (follow-up)**: `vm.stoppedAt` is never cleared on return. So unlock, leave for
  5 s, come back, and then rotate (or a theme, font or window change) more than a minute after that short trip: the
  recreated activity covers, locks and asks while the app is in use. Failing case: `onStart`/`afterRead` with held OPEN,
  unlockedAt 0, stoppedAt 100 000, now 200 000 gives LOCKED. Likely fix: clear `stoppedAt` once the gate is open, with that
  test first. It is outside this issue's scope, so it is left for its own issue.
- Low, **pre-existing, owner decision**: turning App lock on leaves `unlockedAt` null, so the next start (a rotation or a
  2 s trip home) asks at once. Is that intended?
- Low, **accepted, already covered**: CI would be green even if every proof test skipped. The pass criterion above is
  "5 run, 0 skipped" in the report.

**Scope note, minor 2:** the issue says "recreated (not a config change)". A ViewModel flag can only help where the
ViewModel survives, which is a config change (rotation, theme, font) while the confirm covers the activity; that is the
case fixed. A recreate that drops the ViewModel (process death, "Don't keep activities") also drops `unlockedAt`, so it
asks anyway.

### Waiting for the owner (this PR)
- **Public repo, outside this diff:** `app/build.gradle.kts` line 42 puts the homelab's tailnet hostname in the debug
  `SERVER_URL`, and older STATUS.md sections name the dev PC. Both are on `develop` (so in public history) and against
  CLAUDE.md. Not changed here: replacing the debug URL (for example from `local.properties`) and whether to rewrite
  history are the owner's calls.
- Read CI's emulator job on the PR: it is the only run of `ReminderProofTest`.

## Plan 4, phase 5: reminders and the app screens (feat/issue-17, 2026-12-02)

**Stacks on #15's branch (PR #18, `origin/feat/issue-15`), merged at the start; supersedes #18 and through it the
rest of the stack (#16, #13, #11, #9).** The worker opens the PR.

**Pipeline state: not done.** The PR #19 review fixes are in (next section); the gate, zipalign, adb and the
emulator were refused again in that session. `../pipeline/bin/loop gate android` was refused by this session's permissions.
`adb` and `emulator` were refused too, and `winemu` is not on PATH, so **there is no emulator walkthrough, no
screenshots, and no reminder fired on the emulator**. Nothing was worked around. "Done shows in the browser": **not
proven against the snapshot (owner's account).** Nothing talked to the homelab server and nothing signed up anywhere.

### PR #19 review fixes (2026-12-02, one commit each, on top of 716c59f)
Made on the worker's branch `feat/issue-20`, which starts at `origin/feat/issue-17` (PR #19's head, d79360b), so the
commits fast-forward PR #19. Nothing pushed from here.

| # | Commit | Fix | Test, red first? |
|---|---|---|---|
| 1 | d79360b | No network under the reminder lock: presence fetched before the lock, cut at 3 s (none in time = no peers); the notification right after its `fired` record; the announce after the lock, best effort, cut at 3 s; `act()` holds the lock only for its write | `ReminderRunnerTest` +4 (virtual time): Done doesn't wait on a 30 s presence fetch or a 30 s announce; shown before the announce returns; a presence timeout falls back and fires once. (Earlier session's commit; already on PR #19) |
| 2 | 1a8d9c6 | A save sends only the fields the person changed, diffed against what the list or editor started from (the web's rule): the switch changes only `on`; the editor keeps its opening form (`EditReminder.start`). A new reminder or a starter added again writes every field and `deleted: false` | `SyncedRemindersTest` (4, new): a web title merged between the read and the switch survives, only `on` is queued; same for an editor save; a restored starter; nothing changed sends nothing. `TabsControllerTest` +1: the switch and editor pass what they started from. **Red before** (compile: `save(before, after)` didn't exist; the old `save(r)` wrote the stale title back) |
| 3 | (this file) | The review result below, in place of the placeholder | `No-test:` docs |
| 4 | e67fca9 | `ReminderBootReceiver` (not exported; `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` only, any other intent ignored) runs one check, which re-arms the alarm, and keeps the periodic job. `RECEIVE_BOOT_COMPLETED` was already allowed; its allowlist comment now names this use. Not `LOCKED_BOOT_COMPLETED` (the database is in credential-protected storage) | `BootRearmTest` (4, new): boot and update re-arm and keep the job; other intents (incl. locked boot, null) do nothing; a failed check still keeps the job. **Red before** (compile: no `BootRearm`) |
| 5 | (this file) | Timing limits written down (below) | `No-test:` docs |
| 6 | 33dcead | Tab bar and chart labels: `labelSmall` (11 sp) → `labelMedium` (12 sp); chart labels `Ellipsis`, centred, not `Clip` | `TextSizeTest` (new): no `typography.labelSmall`, no `TextOverflow.Clip` in the screens. **Red before** |
| 7 | 59b4a56 | App lock starts covered (`AppLock.Gate.CHECKING`, a blank page) whenever it could have to ask, and opens or locks after the Keystore read (a failed read never opens it); `FLAG_SECURE` while App lock is on and the phone has a screen lock, applied at once from Settings' switch | `AppLockTest` +3: opens covered until the read; no cover when it could never lock or after seconds away; the FLAG_SECURE rule. **Red before** (compile: no `Gate`). The Activity glue is not device-tested (adb refused). A regression here (lock off still covered) was found in review and fixed in 48a4d87 (below) |
| 8 | e0adf17 | Settings remembers `hasScreenLock(context)` per Settings load instead of building a confirm intent on every recomposition | `TextSizeTest.settingsRemembersWhetherThePhoneHasAScreenLock`. **Red before** |
| 9 | 68acac5 | A sync round that merged something (the app's or the 15-minute job's) emits `ScreenTimeService.syncedChanges`; the Reminders list re-reads if it is showing (note kept); the editor is never reloaded under typing | `TabsControllerTest` +1: the list shows the merged title; another screen and the editor are left alone. **Red before** (compile: no `syncedChanges`) |
| 10 | (this file) | One-liners below | `No-test:` docs |

**Timing limits (review timing 5), kept as they are in the MVP:**
- **A clock slot that becomes due while the app couldn't run is skipped after 10 minutes, with no trace.** This is
  the web's LATE rule (`engine.ts`), kept so a phone waking late never bursts old reminders. Reasons it can't run: the
  phone off, Doze holding the inexact alarm, the OEM's battery manager. The next slot is armed as usual.
- **Screen-use reminders depend on the phone being in use at a check** (the alarm, the 15-minute job, app open).
  There is no screen-on trigger in the MVP (no foreground service, no `SCREEN_ON` receiver, which Android only
  delivers to a running process), so a stretch can be noticed up to one check late, or not at all if no check runs
  while the screen is on.
- **OEM battery managers can drop alarms and work:** OxygenOS, HyperOS/MIUI and others (and swiping the app from
  Recents on some of them) may cancel the alarm and stop WorkManager jobs until the app is opened again. The boot
  receiver covers restarts and updates only, and some of them (HyperOS without Autostart, OxygenOS with auto-launch
  off) may not deliver `BOOT_COMPLETED` at all; not checked on a device. The fix, if wanted, is a "don't optimise" hint in onboarding (no
  permission needed for the Settings link) or `SCHEDULE_EXACT_ALARM` (needs the owner).

**One-liners (review minor 10):**
- A notification that fails after `fired` is recorded is only logged (swallowed): the slot is closed everywhere with
  nobody having seen it. The same trade-off as the web (`firing.ts` records first so it never shows twice).
- A peer's presence is dropped until its `device_meta` has synced here (its kind is unknown), so a clock reminder
  can show twice (on the peer and on this phone) until the peer's `fired` event arrives.
- Insights' `localToUtc` uses `atZone` (the earlier offset in an overlap, shifted forward in a gap); the web guesses
  the offset, so at a DST-gap edge the two can differ by an hour for that one hour boundary.

- An editor save on a reminder another device deleted meanwhile keeps it deleted (only the changed fields are sent,
  not `deleted: false`), yet the phone says "Saved." and the reminder stays gone. The web's `saveReminder` does the
  same (it sends the fields, never `deleted`); kept for parity, flagged here. Before 1a8d9c6 the save brought it back.

**Review of these fixes (android-reviewer on 716c59f..68acac5, without my reasoning), labelled:**
| # | Finding | Label | Commit / reason |
|---|---|---|---|
| 1 | Important: App lock off still covered the app on every return (`unlockedAt` stays null), dropping the editor's and Settings' typed fields and possibly the recovery-file write's scope | **Accepted, fixed** | 48a4d87: `onStart` takes the last known setting; known off never covers. `AppLockTest.lockKnownOffNeverCoversTheAppOnReturn`, red first |
| 2 | Minor: editing a reminder deleted elsewhere says "Saved." but stays deleted | **Accepted as a note** | Web parity (one-liner above); the owner can choose "an edit brings it back" |
| 3 | Minor: inside the sync-soon job, `changed()` (REPLACE) cancelled the job before its announce | **Accepted, fixed** | 8208555: `changed()` runs last. `ReminderRunnerTest.theSyncRoundACheckPlansDoesNotCancelItsOwnAnnounce`, red first |
| 4 | Minor: a list reload racing a switch flip can briefly show the old switch | **Rejected (for now)** | The same race already existed between two `goReminders` reads; the reload after the save corrects it; it can't be forced in the JVM tests without a suspension point. A generation counter (as Home's) is the fix if it shows on a device |
| 5 | Minor: FLAG_SECURE blocks screenshots and the copy didn't say so | **Accepted, fixed** | 5fe201b: the switch's note and the confirmation say it. `TabsControllerTest` asserts the confirmation, red first |
| 6 | Low: day-chart labels ellipsize to "10…" or "…" at 360 dp and large font | **Accepted as a device check** | Needs the emulator walkthrough (refused here); TalkBack reads the chart's description |
| 7 | Low: `RECEIVE_BOOT_COMPLETED` only came from WorkManager's manifest | **Accepted, fixed** | 9fcfaef: declared by the app. `BootRearmTest` checks the permission and the unexported receiver, red first |
| — | Ruled out by the reviewer: the 3 s cut is real (`Http.kt` cancels the OkHttp call on cancellation); `changedFields` compares data classes; the boot receiver is not exported | — | — |

**What ran for these fixes (this session, on the Predator):**
- `./gradlew testDebugUnitTest lint assembleRelease --rerun-tasks --max-workers=2 --offline`: **BUILD SUCCESSFUL**
  at 5fe201b (final code): **464 tests in 39 classes, 0 failures, 0 skipped**. Lint: 0 errors, the same 5 warnings
  as before (OldTargetApi, DataExtractionRules, three UseKtx in SecretStore). `assembleRelease`: unsigned APK;
  nothing signed or uploaded. `testDebugUnitTest --rerun-tasks` passed once more on its own.
- One unexplained `BUILD FAILED` (a filtered `testDebugUnitTest` run after e0adf17 printed no compile error and no
  failed test); the same command passed straight after with no change, and the three later full runs from scratch
  passed. Recorded as a one-off, not diagnosed.
- **Not run, refused by this session's permissions (not worked around):** `../pipeline/bin/loop gate android`
  ("This command requires approval"), `zipalign -c -P 16 -v 4 app/build/outputs/apk/release/app-release-unsigned.apk`
  (requires approval), `adb devices` (requires approval), so **no emulator walkthrough and no reminder fired with
  Done on the emulator**. Nothing talked to the homelab server and nothing signed up anywhere.

### What ran (phase 5 session, on the Predator)
- `./gradlew testDebugUnitTest lint assembleRelease --max-workers=2 --offline`: **BUILD SUCCESSFUL** at 7beab05
  (the last code commit before the review): 441 tests in 36 classes, 0 failures, 0 skipped. Lint: 0 errors,
  5 warnings, all from before this phase (OldTargetApi, DataExtractionRules, three UseKtx in SecretStore).
  `assembleRelease`: unsigned APK; nothing signed or uploaded. `--offline` as in every phase (this Gradle can't
  reach Maven). Baseline before any change (#15's branch merged): `testDebugUnitTest` green.
- The shared contract vectors still pass (`ContractVectorsTest` 12, `ContractReviewTest` 10).
- **Not run:** `loop gate android` (refused), `zipalign -c -P 16 -v 4` (not tried again: the gate and adb were
  refused, and it was refused last phase; the release APK is `app/build/outputs/apk/release/app-release-unsigned.apk`),
  any emulator or device run, anything against the snapshot, the Kan card and developer-site updates (no access).

### Vendored web reference refreshed (3849bb1, then 2636c35)
`git fetch https://github.com/onelifestack/onelifestack-app.git develop` worked this time, so the copy is now
**e623dd99** (was b9715567), each file byte-copied with `git show`. Contract files: same blobs, unchanged. Real
changes: the sync re-list rule (`sync/engine.ts`, already ported in #16). New in the copy: `reminders/engine.test.ts`,
`labels.test.ts`, `presenceLoop.ts` (+test), `insights/`, `screentime/firing.ts`, `peers.ts`, `queries.ts`, the
screen-time pages (`web-pages-screentime/`) and `ReminderHost` (`web-components-screentime/`). So the engine tests
below **are mirrored** from the web's, case for case.

### PR #18 review follow-ups (issue #17 comment), one commit each
| # | Commit | Fix | Test, red first? |
|---|---|---|---|
| 1 | be0d63f | Save recovery file: a `CancellationException` is rethrown; the note says "File written. Keep it somewhere safe." (no promise a cloud upload worked). The write moved into `RecoverySave` | `RecoverySaveTest` (4): a stream that throws on close, no stream, a cancel during the write. **Red before** (the old logic moved verbatim first: the cancel became the failure note; the copy said "Saved") |
| 2 | 51c7ac4 | Open recovery file offers `text/plain`, `application/octet-stream` and `*/*`, on the confirm step and sign-in; the 16 KB parse refuses the rest | `PickerTypesTest` (2): the list and both pickers use it. **Red before** (text/plain only) |
| 3 | 83ed060 | Copy clears the clipboard 60 s later if it still holds the code (a newer copy restarts the 60 s; something else copied is left alone; if Android hides the clipboard because the app is in the background, nothing is cleared). Below API 33 the note adds "Until then, other apps may be able to see it." | `ClipboardGuardTest` (3, virtual time). **Red before** (never cleared, old note) |
| 4 | 6316930 | Traced every `LocalDb.get` caller: `SyncedReminders` (only from `AppController.io` on IO), `ScreenTimeService.store()` (refresh/sync from `io`, and the worker), `LocalDb.wipe` (only from `accountGone`, always inside `io`). None on the main thread. Debug builds also turn on StrictMode disk reads/writes with `penaltyLog`. The new phase 5 callers: receivers use `goAsync` + IO; the tabs read through `TabsController` on IO | `No-test:` Android glue (StrictMode); the JVM test from 9f86747 drives every onboarding and Home call. **Not proven on a device** (adb refused) |
| 5 | (this file) | (a)–(d) below | `No-test:` docs |
| 6 | (this file) | Checks | `loop gate android` and adb refused to this session; zipalign not run. Written here as asked, not worked around |

**Follow-up 5, recorded:**
- (a) Past 3 unknown senders in one round, a just-paired device's batch can still be skipped and acked, so this
  device misses it until a full resync (the same trade-off as the web's #771).
- (b) `appLabel`'s equal-stamp rule: a label is written with the lowest stamp `0000000000000-0000-<deviceId>`, the
  same as the unlabelled made-up record, so a device that already took the unlabelled one ignores the label (equal
  stamps are ignored) and keeps showing the package name until a real `app_meta` arrives.
- (c) The `words_pending` → `recovery_code_pending` key rename has no migration: a homelab-only install from before
  #15 with an unconfirmed new account loses the pending flag (acceptable: no released installs).
- (d) CLAUDE.md "Where we left off" updated.

### What is built
- **Engine (`reminders/`, pure Kotlin):** `Schedule` (the web's `schedule.ts`; `zoned` keeps the web's own offset
  arithmetic so a repeated autumn hour lands on the same instant everywhere), `Engine` (`engine.ts` rule for rule:
  device in use, stretch, slots, snooze, late window, no burst, `nextAt`/`nextDue`), `Labels` (`labels.ts`).
  - `Engine.due` is the web's, unchanged. **`Engine.dueOnPhone` is the phone's rule (spec 5.5, 5.11):** a web or
    desktop device in use takes every reminder, even with the phone screen on (the web's rule would let the phone's
    "input now" beat any peer); otherwise clock reminders show on the phone (the fallback when nobody is in use) and
    screen-use ones only while the phone is in use. Sync off: clock reminders always show here, peers ignored.
  - `selfSpans`: the phone's own per-app sessions (and the app in front now) chain into one stretch, so an app
    switch doesn't reset a screen-use count.
- **Host (`ReminderRunner`, pure; the web's `ReminderHost` + `firing.ts`):** reads the reminders, two days of
  events, the account's `settings` (time zone, quiet hours), this phone's spans and others' sessions, opens others'
  presence (`GET /api/relay/presence`) with the data key (kinds from `device_meta`; unknown or unopenable pings left
  out). For each due slot: records `fired` (a synced `reminder_event`) **first** and shows it only if that stored,
  so it never shows twice; announces it (`PUT /api/relay/presence`, state `idle`, `fired` = `<id>|<slot>`, so the
  phone never claims to be "in use" for routing; 409 while paused ignored); then the notification. Then arms the
  next check. Notifications blocked → nothing fires (a `fired` would close the slot everywhere unseen).
- **Notifications:** the reminder's own words, never usage numbers; Done (only when the reminder counts it) ·
  Snooze 10 min · Skip. Each action is a synced `reminder_event` (`Own.event`, id `<rid>|<slot>|<device>|<action>|<at>`)
  and plans a sync round soon (a one-time WorkManager job). Receivers are not exported and work off the main thread.
- **When it checks:** an inexact alarm (`setAndAllowWhileIdle`, **no SCHEDULE_EXACT_ALARM**) at the next due time;
  the 15-minute job (read, sync, check); app open (after the sync round); a restart or an update of the app
  (`ReminderBootReceiver`, re-arms at once; PR #19 review timing 4).
- **Time zone:** slots use the account's `settings.timezone`, default "UTC" exactly as the web (so every device names
  the same slot). A new account made on this phone writes the phone's zone at the starters step if the account has
  none; Settings shows the zone and offers "Use this phone's time zone". **Note for the web:** the web's screen-time
  onboarding never sets `settings.timezone`, so a web-made account's reminders follow UTC hours until someone sets it.
- **Screens** (a bottom bar: Home, Screen time, Reminders, Devices, Settings; functional, following the web pages
  since the canvas could not be read here):
  - **Home:** greeting, date, every device's total with its split, "about the usual", notes for devices behind or
    missing, the next reminder, today's done counts (the canvas's "water ×6" labels), top 5 apps; then this phone's
    own list and the Usage Access warning as before.
  - **Screen time:** Day/Week, earlier/later, bars stacked by device (one colour each), missing or paused devices
    **hatched** at their 7-day average (never 0) with a legend, a device filter, pickups, longest stretch, apps with
    their trend; tap an app → **app detail** (its week, vs last week, per day, busiest 90 minutes).
  - **Reminders:** the web's trigger and today lines, an on switch, New reminder, starters not on the account (or
    deleted) offered again. **Editor:** the web's fields and checks.
  - **Devices:** status (this phone / up to date / behind / paused / missing), last seen, Rename, Pause/Resume sync
    (this phone's reminders follow at once), Unlink with a confirm (`DELETE /api/devices/{id}`; for this phone,
    "Remove this phone" also clears it here), Scan or type a code.
  - **Settings:** profile (the synced display name), account and security (App lock, Sign out of this phone with a
    confirm), **recovery code + file** (shown after the phone's screen lock, Copy clears after 60 s, Save recovery
    file: no words anywhere), notifications and quiet hours (synced), the time zone, data and privacy (Export my data
    as JSON, how to erase), about.
  - **App lock ("biometric lock"):** asks for the phone's own screen lock (which includes its fingerprint or face
    if set) through `KeyguardManager.createConfirmDeviceCredentialIntent`: **no androidx.biometric, no
    USE_BIOMETRIC**. Asks on open and after a minute away.
  - Theme: the sprout's greens on warm neutrals, light and dark. Every screen scrolls; buttons ≥ 48 dp.

### Tests (phase 5)
124 new JVM tests this phase. "Mirrored" = every case of the web's test at e623dd99, same inputs and expectations.
- `EngineTest` (54): **mirrors `engine.test.ts`** (clock: once per slot, missed by >10 min, active hours with the
  end inclusive (11 water slots), weekdays, quiet hours, no burst after waking, fired elsewhere, peer ping, done,
  skip, snooze 10 min, devices list, off; DST gap and overlap, Friday-night window, account time zone; where it
  shows; screen use: 50 min, desktop + self with a 3-min gap, a 6-min gap resets, phone sessions, count from the last
  event, ping, Friday window, snoozed screen slot; `nextDue`). **Phone cases:** nobody in use → clock on the phone,
  screen use nowhere; a desktop in use takes it with the phone screen on; a stale or idle desktop doesn't; screen use
  fires while the phone is in use; sync off; fired event from any device; peer ping; snooze back at +10 min, skip
  closes; quiet hours; woken 11 min late shows nothing and `nextDue` is the next slot; an app switch keeps the count;
  `zoned` in a real zone (gap, repeated hour, Kolkata).
- `LabelsTest` (6): mirrors `labels.test.ts`.
- `ReminderRunnerTest` (15): fallback on the phone records `fired`, queues the `reminder_event` for sync, announces,
  arms the next; no second show; Done/Snooze/Skip events and their outbox changes; snooze re-armed at +10 min and
  shown again; desktop in use; foreign or wrong-key pings left out; fired synced from elsewhere; sync off; account
  zone names the slot; quiet hours; a failing notification keeps the record; no device id; notifications blocked;
  woken 11 min late.
- `InsightsTest` (16): mirrors `insights.test.ts`. `TabModelsTest` (10), `TabsControllerTest` (8), `NavTest` (+3),
  `AppLockTest` (2), `OnboardingTest` (+1, the starters' time zone), and the follow-ups' 9 above.
- **Not mirrored:** the web's screen tests (`*Page.test.tsx`) are React; their rules (labels, done counts, editor
  checks, statuses, hatching) are tested on the pure models instead. Compose drawing has no test (no emulator).

### Review (PR #19 review, on origin/feat/issue-15..7beab05)
The engine matches the web (`engine.ts`, `schedule.ts`, `labels.ts`, case for case). **No critical finding.**
Important, both fixed with a test (see "PR #19 review fixes" above): (1) the receivers' time budget, the lock was held
across the network → d79360b; (2) stale writes overwrote another device's edit → 1a8d9c6. Timing: (4) re-arm on
boot and update → e67fca9; (5) written up above. Minors 6–9 → 33dcead, 59b4a56, e0adf17, 68acac5; 10 written up above.

### Waiting for the owner (phase 5)
- **No new permission and no new dependency.** No SCHEDULE_EXACT_ALARM: an inexact alarm can come late under Doze,
  and a clock slot more than 10 minutes late is skipped (the engine's no-burst rule, tested) and the next one armed.
  If you want reminders on the minute, SCHEDULE_EXACT_ALARM (or USE_EXACT_ALARM) is the permission to approve.
- **No androidx.biometric / USE_BIOMETRIC:** App lock uses the screen-lock confirm screen instead. Say if you want
  the biometric prompt itself (needs the dependency and the permission).
- **My calls you can overrule:** the phone's routing rule above (`dueOnPhone`); the phone's presence ping is
  `idle` with `fired` only (it never claims to be in use); a new account's starters take the phone's zone; nothing
  fires while notifications are blocked; App lock asks again after 60 s away.
- **For the web:** `settings.timezone` is never set by the web's onboarding (UTC slots).
- **The look:** the canvas (claude.ai artifact) was not opened from this session; the screens follow the web pages.
  Please check them against the canvas on the emulator.
- **Device checks still to do (adb refused here):** the walkthrough of every screen at 360 dp, large font, light
  and dark; one reminder firing on the emulator and its Done writing a `reminder_event`; Done showing in the
  browser on your snapshot account.

**Supersedes #13** (and through it #11 and #9). Branch feat/issue-14 = feat/issue-12 (PR #13, taken unchanged: the
merge fast-forwarded to bdf9bd3), then the vendored web copy refreshed to onelifestack-app develop 28e651b3 (bc35641,
b4e2899), then the #13 review follow-ups (issue #14 comment), then plan 4 phase 4. #9, #11 and #13 can be closed
once this one merges.

**Pipeline state: not done.** `loop gate android` has never run on this work (refused again this session: the
command needs an approval this headless session can't give). There has been no device smoke pass and no emulator
run: **not proven on the emulator.** The plan's "emulator + browser on the snapshot" check: **not proven against the
snapshot (unowned).** Nothing talked to the homelab server and nothing signed up anywhere. Only the commands listed
under "What ran" have run.

## Plan 4, phase 4: sync (feat/issue-14, 2026-12-01)

### What ran (this session, on the Predator)
- `./gradlew testDebugUnitTest --offline --max-workers=2`: BUILD SUCCESSFUL at e7476af (the last code commit):
  282 tests in 23 classes, 0 failures, 0 skipped.
- `./gradlew testDebugUnitTest lint --offline --max-workers=2`: BUILD SUCCESSFUL at e7476af. Lint: 5 warnings, all from before
  this phase (OldTargetApi, DataExtractionRules, three UseKtx in SecretStore), no errors. `--offline` as in every
  earlier phase: this Gradle can't reach Maven (PKIX), so the issue's command without it can't resolve anything.
- `./gradlew assembleRelease --offline --max-workers=2`: BUILD SUCCESSFUL at 88eba49, at 17f33c0, and at 5d917f9
  (same code as e7476af, the last code commit). Unsigned APK; nothing signed or uploaded.
- The shared contract vectors still pass (`ContractVectorsTest`, 10 tests; `ContractReviewTest`, 10).
- **Not run:** `loop gate android` (needs approval), `zipalign -c -P 16 -v 4` (blocked by this session's
  permissions, as was a Python check of the zip offsets), any emulator or device run, anything against the snapshot,
  `loop similar` / `loop lesson list` (refused to the reviewer as well), the Kan card and developer-site updates (no
  access from this session). No second review of the commits after 88eba49 (the fixes to the review's findings).

### #13 review follow-ups (issue #14 comment), one commit each
| # | Commit | Fix | Test, red first? |
|---|---|---|---|
| 1 | 56090ef | Nullable `hlc` on `st_app`, `st_usage_hour`, `st_session`; `st_device` table; pure `RecordMerge` (the web's `merge.ts`, rule for rule) over a narrow `SyncDb` | `RecordMergeTest` (10): strictly greater wins, equal/older ignored, stamp kept and nothing queued, lowest-HLC `app_meta` loses to a real one and is stored when none exists, two made-up ones settle the same everywhere, an event kept once. Red before: did not compile (no `RecordMerge`) |
| 2 | df49c68 | While Finishing, Back, "Use words instead", "Type a code", "Sign in" and "Show code" do nothing (they used to leave the screen) | `nothingLeavesFinishingEarlyAndTheRootIsStoredOnce`: the join's `/me` suspends; every way off the screen plus `clear()` happens mid-join; Finishing holds, one join, one registration. **Red before** (left for SignIn). **Red with `withContext(NonCancellable)` removed** (`clear()` cancels, `finishJoin` catches the cancellation and lands on Home before the join is stored); green with it |
| 3 | (this file) | Release build check | `No-test:` see below |
| 4 | 1b7e7a7 | `KeyedOpener`: the open database is compared with the stored `db_key` on every get; a key cleared by `joinedByPairing` (or replaced) closes it and deletes its file before a new one starts. `ScreenTimeStore`: a session already stored adds no hours; session and hours in one transaction | `KeyedOpenerTest` (3, red before: did not compile; the rule was in Android-only `LocalDb`). `aSessionSeenAgainDoesNotAddItsHoursAgain`: **red before** (2400 s for 1200, run on the previous commit in a scratch worktree) |
| 5 | df48e5a | `refreshHome` takes a generation number; an older answer (or failure) is dropped | `aStaleReadNeverReplacesANewerOne`: **red before** (the older 600 s read that answered last won) |
| 6 | 09902f8 | Usage step: "Sync comes in a later update"; Home: the 15-minute update may be delayed on OxygenOS, HyperOS and others. **Then 88eba49**, which ships sync, says what sync does on the Usage and Sync steps (no "coming soon" for sync any more) | `No-test:` copy |

**Follow-up 3, release build:** `assembleRelease` passed (above). **16 KB alignment: not run** (zipalign blocked;
the APK is `app/build/outputs/apk/release/app-release-unsigned.apk` if you want to run
`zipalign -c -P 16 -v 4` on it). Merged release manifest, exported components:
- `MainActivity` (launcher);
- WorkManager's `SystemJobService` (exported, `BIND_JOB_SERVICE`);
- WorkManager's `DiagnosticsReceiver` (exported, `android.permission.DUMP`);
- ProfileInstaller's `ProfileInstallReceiver` (exported, `android.permission.DUMP`).
Everything else is `exported="false"` (CameraX's metadata service, the startup provider, WorkManager's
ForceStop and Reschedule receivers, Room's invalidation service).

### What is built
- **Merge (`sync/RecordMerge`)**: whole-record LWW by HLC as plain strings, strictly greater wins, for `usage_hour`,
  `session`, `app_meta`, `device_meta`; `reminder_event` first-seen-kept; `reminder` and `settings` field by field
  (a tie keeps the stored value). Malformed changes are ignored, never thrown. A received record is never
  re-stamped and never queued.
- **Own writes (`sync/Own`)**: every write of this phone stamps a fresh HLC (`st.hlc`, never backwards) and queues
  its change in the same transaction: `usage_hour` (whole record), `session`, `device_meta`, reminders (only changed
  fields, one stamp), `reminder_event` (API ready for phase 5).
  - **Made-up `app_meta`** for an app this phone has no record of: category from the built-in map or Other, stamp
    `0000000000000-0000-<deviceId>`, written only if still no row. A category the person picks gets a fresh HLC
    (`Own.setCategory`; no screen for it until phase 5).
  - **My call: a label for a made-up record** (the app was stored under its package name, the phone now shows a
    label) stays in the made-up range: `0000000000000-<counter+1>-<deviceId>`, so it reaches devices holding the
    made-up one but never beats a real record. A real record is never relabelled automatically.
- **Engine (`sync/SyncEngine`, the web's `engine.ts`)**: list devices; not listed → unlinked; paused → no pull, no
  push. Pull page by page (each batch opened with its sender's key from the list; unknown, revoked, spoofed or
  tampered: skipped and acked), merge, follow received stamps up to a day ahead, ack. Push the outbox in batches of
  at most 500 changes and 900 KiB sealed; the seq range is saved before sending (never reused); one change too big
  alone is dropped with a logged reason. **Full resync:** a copy of every row held here (every device's) goes to
  each live device that never had one from here; a device seen signed out is forgotten and gets a fresh copy, so a
  device away longer than the relay's 30 days, or a new one, is caught up by whoever is online.
- **Runner (`sync/SyncRunner`)**, run after each read: on app open (Home), by the 15-minute job (read, then sync),
  and at the end of onboarding (starters saved). No FCM. Nothing at all until onboarding is over. Relay pages that
  would pass the 1 MiB answer cap are fetched in smaller pages. Before each round:
  - own `device_meta`: kind `android`, `tracking` `ok` or `no_access` (the wire value; the issue says "revoked", and
    RECORDS.md and the web accept only `ok`, `no_access`, `none`), `usageUntil` = the watermark of the last fully
    processed UsageStats read, pickups of the last 30 days; written only when something changed;
  - reminder fields saved before this phone had a device id are stamped and queued;
  - onboarding's sync choice is sent once as `PATCH /api/devices/{id}` `{sync}`.
- **Unlink:** this device no longer in `GET /api/devices` (or a 404 on its own `PATCH` that the list confirms) →
  the runner deletes the database and every Keystore-wrapped secret (`secrets.clear()` drops the wrapping key too),
  and the app goes to Welcome ("This phone was removed from your account…"). If the job wiped while the app was
  open, the next round finds no account and goes to Welcome too. **How I read Review Focus 4 ("next sync gets 401
  → wipe"):** a bare 401 is not a wipe, because an expired sign-in answers 401 too. A 401 asks for the password
  (root kept); signing in again then re-binds, and a device the account no longer lists is wiped there
  (`ensureRegistered`). So an unlinked phone ends wiped either way.
- **Pause/resume:** a paused device (`sync: false`) neither pulls nor sends; its outbox waits and goes on resume.
  Onboarding's "Keep sync off" pauses this phone on the server; "Turn sync on" sends `sync: true`; skipping the step
  leaves the server's default (on). There is no pause toggle on a screen yet (Devices is phase 5).
- **Storage:** Room schema 1 is still unreleased, so no migration: `st_device`, `st_settings`,
  `st_reminder_event`, `st_kv`, `st_outbox` added; `st_reminder` is now the web's field map (`{field: {v, h}}`).
  Home counts only this phone's sessions (other devices' arrive in the same table).
- **Transport:** `OlsApi` gained `setSync`, `sendBatch`, `fetchBatches` (`limit=200`), `ack`; `DeviceView` gained
  `sync`. The relay only ever gets sealed envelopes (a test checks the fake relay never saw a reminder title or an
  app id).

### Tests (phase 4)
- `SyncEngineTest` (21, on a Kotlin port of the web's `fakeRelay.ts`, pages of 3): every case of the web's
  `engine.test.ts` but one. The web's "a second call gets the round in flight" is different here: a second call waits,
  then runs its own round (so it also sends what changed meanwhile). That is tested on the runner the app and the job
  share (`twoCallsAtOnceRunOneRoundAtATime`, red without the lock). Plus: two devices exchange usage, sessions, app and device meta, reminders and events both ways
  (stamps kept); made-up `app_meta` vs a real one and a picked category; a re-delivered batch changes nothing; pause
  stops both ways and resume sends what queued; a late round pulls 40 queued batches; reminder fields kept before a
  device id are sent once it has one.
- `SyncRunnerTest` (9, the real reader and store, a relay that answers 401 to a revoked token as the server does):
  the phone's usage and `device_meta` reach the other device and Home counts only the phone; Usage Access revoked →
  `no_access` with `usageUntil` at the last good read; an unlinked token is signed out, not wiped; a list without
  this phone wipes data and secrets; 401 keeps everything; nothing leaves before onboarding is over; "Keep sync off" pauses and stops both ways until resumed; a job nine
  hours late catches up from the system's history and the relay.
- `OnboardingFlowTest` (+5): a words sign-in skips the starters and the sync step; **an unlinked phone (its token
  401, as API.md line 99 says) is signed out by sync, then wiped to Welcome when the person signs in again**; an
  unlinked round lands on Welcome with the account gone; a wipe by the job is noticed
  on the next open; a 401 asks for the password and keeps the root.

### Review (android-reviewer on origin/feat/issue-12..88eba49, without my reasoning)
It read the code against the vendored API.md, RECORDS.md, engine.ts, merge.ts and the plan. It ran nothing (its
`loop audit` and `loop lesson list` were refused). Each finding is labelled below, with its commit and test. "Red
before" means run on 88eba49 in a scratch worktree.

| Finding | Label | Commit | Test |
|---|---|---|---|
| H1: a relay page over Http's 1 MiB cap (two big envelopes, e.g. a full copy) was refused every round, so the cursor never moved | accepted | d849730: `fetchBatches` halves the page size until it fits (one batch is under 900 KiB) | `aRelayPageOverTheCapIsFetchedInSmallerPages`, red before (`bad_reply`) |
| H2: a words sign-in went through the new-account path, and its starters step overwrote the account's edited starters by sync | accepted | 06dcfe7: a words sign-in onboards as a join (no starters, no sync step), like the web | `aWordsSignInSkipsTheStartersAndTheSyncStep`, red before |
| M3: an unlinked device's token is 401 everywhere, so "not listed → wipe" never happens for real; the test's fake listed devices without auth | accepted (tests and docs) | fc37f00: the fake has a bearer mode; tests show 401 → SignedOut, nothing wiped; a list without this phone → wipe | 401 and "unlinked" can't be told apart, so the phone is wiped when someone signs in again on it (`ensureRegistered`), **not** on the next sync. A lost phone that nobody signs in on keeps its encrypted data. **Your call:** this matches API.md; Review Focus 4's "next sync gets 401 → wipe" would also wipe phones whose sign-in only expired |
| M4: Home's read is followed by a sync, so a phone could send data before the person answered the sync step | accepted | fc37f00: no sync until onboarding is over | `nothingIsSentBeforeOnboardingIsOverAndKeepSyncOffSendsNothingEver` (red before: did not compile) |
| M5: a device paused (or away) for more than the relay's 30 days stays in its peers' `st.peers`, so it never gets a new full copy and misses that period | **not fixed: for you and the web** | none | The web's engine does exactly the same. Fixing it only here would make the two disagree on when a full copy is due. Proposal: a device whose last pull is over 30 days old asks for one, or peers resend when they see `lastSeenAt` is over 30 days old. Needs a contract change |
| L: Room schema changed while still at version 1 | accepted (note) | none | **Uninstall or clear the app's data** on any phone with an issue-12/13 build before the smoke pass, or Room refuses the old file |
| L: one `usage_hour` change per session in an hour | accepted | 17f33c0 | `aReadQueuesOneUsageHourChangePerHour`, red before (4 for 1) |
| L: a batch from a device registered after this round's device list is skipped and acked | not fixed (same as the web): **for you, with M5** | none | The relay counted it as delivered, so the sender never resends it. If it was the new device's full copy, this device misses that device's history until a contract-level resync exists (M5). The window is one round (seconds). A fix (don't ack a batch whose sender isn't listed yet) must land in the web too |
| H1 (second part): a large page may outlast the 30 s call timeout on a slow connection | rejected for now | none | A timeout is a network error, so the round fails and the next one tries again from the same cursor. Nothing is lost, but a page that always times out would never pass. After the H1 fix a page is at most about 1 MiB; on a link too slow for that in 30 s, sync waits. To change if the device pass shows it |
| L: the outbox grows without limit while paused | rejected (by design) | none | Paused means "keeps receiving, can't send" (API.md); the outbox is what goes on resume. With one change per hour per read (17f33c0) it grows by roughly the hours used plus one `device_meta` per read. No cap, like the web |
| (from the final check, not the reviewer) the reader cached a database that `KeyedOpener` may close | accepted | e7476af | `No-test:` Android glue; the reader now looks the database up per call |
| L: Home said "nothing is lost, it catches up" | accepted | 17f33c0 | `No-test:` copy: "catches up from the last few days the phone keeps when the app next runs" |

Also ruled out by the reviewer: `KeyedOpener` can't wipe on a Keystore hiccup (`SecretsLost` is thrown, never a
null). Merge, field changes, `maxStamp`, sealing and seq reservation match the web rule for rule.

## Approved by the owner (2026-12-01)
(Issue #14 comment.) Permissions: INTERNET, CAMERA, PACKAGE_USAGE_STATS, POST_NOTIFICATIONS, WAKE_LOCK,
RECEIVE_BOOT_COMPLETED. Dependencies: OkHttp, kotlinx-coroutines, core-splashscreen, CameraX, ZXing,
lifecycle-compose, BouncyCastle, Room (+KSP), SQLCipher, WorkManager. The snapshot hostname in the debug build's
server URL.

## Waiting for the owner
- **Phase 4 adds no permission and no dependency.** ACCESS_NETWORK_STATE stays removed: the sync runs inside the
  existing 15-minute job with no network constraint (offline, the round fails and the next one tries again).
- **Phase 4 calls you can overrule:** the made-up label rule, the reading of Review Focus 4 (review M3), "skipping
  the sync step leaves sync on", no sync at all until onboarding is over, and a words sign-in onboarding as a join
  (no starters, no sync step; all above).
- **Phase 4, needs a decision with the web (review M5 and the last low):** a full resync for a device away more
  than 30 days, and not acking a batch from a sender not yet listed. Both are the web's behaviour today.
- **Before the device smoke pass:** uninstall or clear data on any phone with an issue-12/13 build (schema 1
  changed while unreleased).
- **Not named in the approval, so still waiting:** test-only org.json 20240303 and kotlinx-coroutines-test; the
  lifted transitive versions in `constraints {}` (exifinterface, okio, kotlin-stdlib-jdk8, appcompat, fragment);
  the `<queries>` element; commit c055818 (allowlist rename); docs/PLAN.md.
- **Earlier notes, kept for the record** (the permissions and dependencies in them are approved above):
- **Plan 4 phase 3 asked for these (now approved):**
  - **New dependencies (c4917cf), from the local Gradle cache (`--offline`):**
    - Room 2.8.3 (runtime, ktx, compiler) and the KSP plugin 2.2.20-2.0.3;
    - SQLCipher for Android 4.20.0 (`net.zetetic:sqlcipher-android`, which pulls androidx.sqlite 2.7.0);
    - WorkManager 2.11.2 (`work-runtime-ktx`).
  - **New permissions, each in its own commit:**
    - PACKAGE_USAGE_STATS (197d20b): Usage Access, asked for after a reason screen;
    - POST_NOTIFICATIONS (c8ac269): reminders, Android 13+, asked for in onboarding, skippable;
    - WAKE_LOCK (1656cc5) and RECEIVE_BOOT_COMPLETED (a247e0e): merged in by WorkManager, used at run time (a
      wake lock while a job runs; the periodic job survives a restart).
  - **Removed from the merged manifest:** WorkManager's FOREGROUND_SERVICE and its SystemForegroundService
    (`tools:node="remove"`). No foreground service in the MVP; nothing calls `setForeground`.
  - **Still removed: ACCESS_NETWORK_STATE.** WorkManager declares it, and phase 2's `tools:node="remove"` strips it.
    The usage job has no network constraint, so it shouldn't need it, but that is unverified on a device. Phase 4's
    sync jobs, if they use a network constraint, will need it back (your yes).
  - **`<queries>`** for launcher and home-screen apps (not a permission, not QUERY_ALL_PACKAGES), so Home can
    show app names and icons on Android 11+.
- **Data at rest: SQLCipher (my call, as the plan allows).** The whole Room database is encrypted, with a random
  32-byte key held only in SecretStore (Keystore-wrapped). With no key (new install, or the account left this
  phone) the old file is deleted. App icons are kept in memory only, and WorkManager's own plain database gets no
  input data. Field sealing was rejected: it would leave times and row counts readable and make day queries
  awkward.
- **My calls you can overrule:**
  - **A phone added by QR** gets name → Usage Access → notifications, and no starters or sync step (spec 5.7: it
    gets the account's reminders by sync). The issue lists every step for every new device; I followed the spec.
  - **Skipping the sync step** records no choice (phase 4: sync stays as the server has it, on).
  - **An install already signed in with no onboarding record** (only builds from before this phase) is onboarded
    as a new account.
  - **A pickup** is the screen turning on (SCREEN_INTERACTIVE), counted by local day. Below Android 9 the phone
    doesn't report it, so pickups are unknown, not zero.
  - **The first read** counts from the local midnight of the day it runs (no back-fill of earlier days).
- **Copy:** the canvas page was not read (the Docs tool's read was refused by this session's permissions). The
  onboarding and Home words are mine and plain; please check them against the canvas.

- **Plan 4 phase 2b/2c asked for these (permissions, dependencies and the debug URL now approved):**
  - **Permissions, in their own commit (368c756):** INTERNET (the app now syncs with the account's server; the
    owner's brief asked for it) and CAMERA (Devices → Scan a code, asked for only on that screen;
    `uses-feature camera.any required=false`, so phones without a camera type the code). You can drop the commit.
  - **Dependencies (e013736, changed in a541be5):** OkHttp 4.12.0, kotlinx-coroutines 1.10.2, core-splashscreen
    1.0.1, CameraX 1.5.1, lifecycle-viewmodel/runtime-compose 2.9.4, ZXing core 3.5.3 (draws **and now reads**
    the QR). **ML Kit is gone** (ruling 1, phase 2c). Test-only: coroutines-test, org.json 20240303.
    - **Offline build:** the versions are the ones already in the local Gradle cache. This session's Gradle cannot
      reach Maven (TLS handshake refused, PKIX), so `--offline` is used.
    - **Lifted versions, all in `constraints {}`:**
      - CameraX asks for exifinterface 1.3.2, which isn't cached: lifted to 1.4.1.
      - OkHttp 4.12 asks for Kotlin 1.8/1.9 artifacts that aren't cached: okio lifted to 3.16.0 and
        kotlin-stdlib-jdk8 to 2.2.10.
      - **New in 2c:** with ML Kit gone, CameraX's camera-view asks for appcompat 1.1.0 and fragment 1.1.0, which
        aren't cached. They are lifted to appcompat 1.6.1 and fragment 1.3.6, the versions ML Kit used to pull in,
        so the runtime classpath is unchanged for them. No new library.
  - **Debug server URL:** `https://homelab.tail38d2ad.ts.net:8445` is a `buildConfigField` for debug, as plan 4
    says. Release has `""` and every call answers "This build has no server set". A reviewer flagged that a
    personal hostname is now in the repo. Kept, because the plan names it.
- **Phase 2c choice you can overrule: Collecting keeps polling when the app leaves the foreground.** The brief says
  ON_STOP cancels pairing. The code cancels a showing code (claimed or not) but not the collect step, after "They
  match":
  - **Why:** collecting lasts seconds, and the token is minted once. Cancelling mid-answer could lose it and leave a
    half-joined account.
  - **Limit:** the 10-minute cap (counted again from "They match") still ends it, and a test pins that.
  - **To overrule:** say so, and ON_STOP will cancel Collecting too.
- **The vendored README is out of date on typed words.** The code follows ruling R-P3-6 as tightened in phase 2c
  (`WordsRule`): typed words are kept only when they open the account check. With no check they are refused
  ("Your words can't be checked yet. Use another device instead."), empty account or not.
  
  `AccountCheck.acceptsRoot` is now `AccountCheck.opens` and takes only a blob, so "no check" can't be mistaken
  for "accepted".
- **Contract question, still open:** README line 114 says the claimer "ignores any later ready"; line 116 says any
  nonce change aborts. The code aborts (`nonce_changed`), as the web's `claimPairing` does after the reveal.
- **Still open from phase 2:**
  - BouncyCastle 1.81: approved 2026-12-01.
  - Commit c055818 (allowlist rename) needs your yes.
  - docs/PLAN.md is still the empty template.

## Plan 4, phase 3: tracking and onboarding (feat/issue-12, 2026-12-01)
Nothing talked to the homelab server: no sign-up anywhere. Everything is proven with unit tests and fakes.

### PR #11 review follow-ups (issue #12 comment), one commit each
| # | Commit | Fix | Test, red first? |
|---|---|---|---|
| 1 | e71e08f | Scanner asks CameraX for 1280x720 analysis frames (`ResolutionSelector`, closest higher then lower); ZXing `TRY_HARDER` | `decodesAScreenSizedQrIn640x480And1280x720FramesAtAnyRotation`: the app's QR area-downscaled into 640x480 and 1280x720 frames, upright and rotated 90°, at 25% and 14% of the height. Red before (the rotated 14% frames need TRY_HARDER). Whether a real camera grants 1280x720 under the default 4:3 aspect strategy is **unchecked** (device only) |
| 2 | 2e58693 | `analysis.clearAnalyzer()` before unbinding and `executor.shutdown()` | `No-test:` CameraX lifecycle, no camera on the JVM, no emulator |
| 3 | 4cbf384 | At least 2 s between new pairings (`MIN_CREATE_GAP_MS`) | Virtual clock, constant 410: ≤ 30 creates a minute. Red before (the fake stopped the loop at 500) |
| 4 | 918b67e | A claim restarts the 10-minute clock | Claim at 9:50, still waiting at 10:52, expired 10 min after the claim. Red before |
| 5 | 7f29c37 | Everything after `run()` returns (Finishing, the join, the next screen) runs in `withContext(NonCancellable)` | `No-test:`. The guard test (Back / "use words instead" as the done poll arrives, with a suspending `me`) is green before **and** with the protection replaced by `coroutineScope`: `finishJoin`'s catch-all takes the CancellationException and the resume path then completes the join. It guards the outcome, not the mechanism |
| 7 | 08f2707 | Collecting says "Keep this screen open until it's done." | `No-test:` copy |
| 8 | 0818bff | An oversized **error** body is dropped and its status's code kept (401 unauthorized, 410 gone, 429 + Retry-After); an oversized success is still `bad_reply` | Red before (`bad_reply`). Plus a pin: `BuildConfig.SERVER_URL` and both `buildConfigField` lines are https or empty (green from the start) |

Items 6 and 9 skipped, as the comment says.

### What is built
- **Engine (pure Kotlin, `usage/`):**
  - `UsageSource` (UsageStatsManager on the phone) and `UsageStore` (Room on the phone, memory in tests).
  - `Sessionizer`:
    - RESUMED opens a session. A pause closes it, unless the same app resumes within 5 s (moving between its
      screens). Another app, screen off or a shutdown closes it too.
    - Screen on opens nothing: a lock-screen glance isn't app time.
    - A late PAUSED/STOPPED of an app not in front is ignored.
    - A restart since the last known moment ends an open session at that moment, never later.
    - The launcher and the system UI count as nothing in front.
  - `UsageReader`:
    - **Watermark:** reads from just after the last processed event, so a late job catches up from the system's
      history. It keeps `usageUntil` (the last read with access) separately.
    - **Usage Access off,** before or after the read (an empty answer may be the revocation itself): no rows,
      `tracking = no_access`, no watermark move.
    - **Running session:** shown on Home only up to the last read with access, and stored only once it ends (never
      double-counted).
    - **Racing readers:** single-flight per process, and the store applies a read only over the version it started
      from.
  - **Records:**
    - `usage_hour`: seconds per **UTC** hour, whole-second marks, so an hour never passes 3600.
    - `session` ids are `deviceId|appId|start`.
    - Days are **local**, from a zone log in the state. A session across midnight, or across a zone change, splits
      where the person's day did. The zone change counts from the read that first sees it.
    - Pickups are counted by local day.
    - Sessions are kept 30 days.
  - `Categories`: a built-in map of about 100 common packages; unknown apps are Other.
- **Phone side:**
  - `AndroidUsageSource` (AppOps for access; RESUMED/PAUSED/STOPPED, screen events from 28, shutdown from 29).
  - `LocalDb`: Room, tables like the web's `st_*`, SQLCipher.
  - `ScreenTimeService`: one reader shared by app open and `UsageWorker`, a unique 15-minute periodic job (KEEP).
  - `AppInfo`: labels stored, icons in memory.
- **Onboarding (`onboarding/`, spec 5.7):** name → Usage Access (reason, "Open settings", noticed on return) →
  notifications (13+) → starters → sync on/off or "Turn sync on and add your other devices" (Devices).
  - Every step but the name is skippable.
  - The step is kept in Secrets after each one, so it resumes after process death.
  - One router: every route to Home shows the unfinished step instead.
  - The name goes to `PATCH /api/devices/{id}`, and is retried on start until there is a device id.
  - Starters are copied from the web's `starters.ts`, and pinned to the vendored file by a test.
- **Home:** today on this phone (total, pickups, longest stretch, apps with icon, name, category and minutes),
  read on app open, plus a Usage Access warning when it is off ("missing, not zero").

### Tests and red-first record
- `UsageReaderTest` (22): every "Done when" case: app switch, screen off mid-app, midnight split (IST: local
  midnight mid UTC hour), hour split, time-zone change mid-session (London → India: 25 + 5 min, not 30/0 or
  10/20), open session not double-counted, revoked access (no rows; also revoked during the read), a late job
  catching up. Plus: restart, shutdown, the merge window, a pause right at read time, two racing readers, no
  device id yet, pickups below Android 9, first read from local midnight, the 30-day drop, hour arithmetic, the
  stretch, categories.
- `OnboardingTest` (7), `OnboardingFlowTest` (14).
- `UsageReaderTest` is now 25, with three review regressions.
- **Order:** these were written right after their code, in the same session, not before it. To show they bite,
  protections were removed by temporary edits and reverted:
  - **Engine** (`22 tests completed, 4 failed`): the after-read access check, the restart rule, the running session
    capped at the last read, the zone log.
  - **Controller** (`24 tests completed, 5 failed`): the onboarding router, the grant check on return.
  - **Seen red before its fix:** `anUnfinishedOnboardingResumesAfterSignInAgain` (`10 tests completed, 1 failed`).
- **Not unit-tested:** the Android glue (UsageStatsManager mapping, Room/SQLCipher store, WorkManager, AppInfo) and
  the Compose screens. No Robolectric here, no emulator.
- **Changed tests:**
  - `onboardingResumesAfterTheProcessDies` (my own, this phase) now grants access after the restart. Review M2
    made a grant given before the restart count at start; the test checks the same thing, resuming at the step.
  - `MemoryUsageStore` (the fake) writes app rows as given, matching the Room store after L11.

### Phase 3 review (android-reviewer on f778889..56515fe)
Each accepted fix that could be tested on the JVM has a regression test seen red first.

| Finding | Label | Why / fix |
|---|---|---|
| H1 a late ACTIVITY_STOPPED of an app's previous screen ended its session (Android 10+): ~10 s counted for 10 min | accepted (456d1ef, 2fee2ef) | The state keeps the front activity's class, so only its own pause counts. That still failed for two screens of the **same** class (the advisor found it), so STOPPED is no longer read at all: an activity leaving the front reports PAUSED first. The mapping is pure (`UsageEventCodes`) and pinned. Both tests red first |
| M2 a grant made while the process was dead went unnoticed (onStart came while Loading) | accepted (a3f95ab) | `start()` checks access when it restores the USAGE step. Test red first |
| M3 Home showed "0 min" and "0 pickups" under "missing, not zero" | accepted (cf9e59f) | With access off: no total when nothing was counted, earlier time labelled, pickups dropped. Test red first |
| M4 reminders couldn't be saved for a second account in the same process (closed database kept) | accepted (e9978c2) | The store is looked up on each call. `No-test:` Room on a device |
| M5 app icons loaded on the main thread | accepted (e9978c2) | `produceState` on IO. `No-test:` Compose |
| L6 an app resumed just before screen-on never opened a session | accepted (456d1ef) | A resume ≤ 5 s before screen-on opens at screen-on. Test red first. Device ordering unverified |
| L7 a QR join cut off mid-finish was onboarded as a new account | accepted (00f22f7) | The onboarding record is written with the root, in one `putAll`. Test red first |
| L8 copy promised reminders and sync this build lacks; "nobody else can read it" was absolute | accepted (3afadc7) | Copy says what is true now. `No-test:` copy |
| L9 granting access days after skipping pulls in usage from the first no-access day | **for the owner** | It reads the system's own history (kept several days). Keep, or count from the grant only? Unchanged |
| L10 a wall clock set back loses events until it passes the stored position | rejected for now | Rare (manual clock change); the events since are lost, never doubled. Follow-up: detect `now < eventsFrom` and re-anchor |
| L11 a package name stored for lack of a label stuck forever | accepted (6355219) | Re-sent when the phone shows the label; app rows written as given. Test red first |
| L12 a failed read left Home spinning | accepted (cf9e59f) | Home says the read failed. Test red first |
| L13 the worker logged its own cancellation as a failure | accepted (e9978c2) | CancellationException is rethrown. `No-test:` WorkManager |
| (mine, 984786f) Sign in again during onboarding skipped to Home | accepted | The step resumes. Test red first |
| Advisor: with access on but nothing read yet, Home showed "0 min" | accepted (56c4e1d) | See re-review 1 |

### Re-review of the fixes (android-reviewer on 56515fe..45f05cb)
The reviewer found that H1 (incl. trampoline, see-through and same-class screens) and L7 hold. Nothing high.

| Finding | Label | Why / fix |
|---|---|---|
| 1 (medium) with access on and no device id yet, Home showed "0 min · 0 pickups" | accepted (56c4e1d) | Until the first read (`usageUntil` null) Home shows no number: "Counting starts once this phone has finished joining your account." Test red first |
| 2 a re-sorted Home list could leave a row with another app's icon | accepted (ce29bcd) | `key(appId)` per row. `No-test:` Compose |
| 3 the read-failed note was hidden behind old numbers, and over-promised | accepted (56c4e1d) | Shown above old numbers too; says it tries again on the next open. The test was green before (the model already had the flag; the fix is on the screen) |
| 4 the tracker table changed in 456d1ef without a schema version bump | accepted as a note | Schema 1 has never been installed anywhere (no device run). **Before the first install** this stays version 1. Any later change needs a version bump and a migration |
| 5 a label for an app outside `<queries>` never arrives; a visible one only when it's used again | **for the owner** | Wider package visibility (QUERY_ALL_PACKAGES) is a Play policy question. Kept to launcher + home apps; the package name shows meanwhile |
| 6 Usage Access copy still promised reminders and contradicted itself about sync | accepted (ce29bcd) | Copy says what is true. `No-test:` copy |
| 7 the L6 rule might count a lock-screen glance if the top app resumes behind the lock screen and PAUSED comes late | open, device check | At most the seconds until the screen turns off (SCREEN_OFF closes it). The event order needs a phone with a secure lock screen. First device check for screen time |

The reviewer could not run `loop audit` or `loop lesson list` (refused). It did not read the workspace lessons.

### Checks (this session, after the last code commit ce29bcd)
- **Passing:** `./gradlew --offline --max-workers=2 --continue testDebugUnitTest lint lintRelease assembleDebug
  assembleRelease check assembleDebugAndroidTest processDebugManifest processReleaseManifest` ended with
  `BUILD SUCCESSFUL in 3m 14s` and no `FAILED` or `What went wrong` line in the log.
  - **The run before it was cut off:** `Gradle build daemon has been stopped: stop command received`, from outside
    this build. The rerun above passed.
  - **JVM tests:** 229, 0 failures. New suites: UsageReaderTest (26), OnboardingTest (7), OnboardingFlowTest (16).
    Changed: QrImageTest (6), PairingDriversTest (13), AppControllerTest (16), OlsApiTest (17).
  - **Lint:** `lint-results-debug.txt` and `lint-results-release.txt` each report 0 errors and 5 warnings, all from
    before this phase (OldTargetApi, DataExtractionRules, 3× UseKtx in SecretStore). Two new warnings were
    answered in 984786f:
    - InlinedApi: the notification request is guarded to Android 13+.
    - StaticFieldLeak: suppressed with the reason, since it holds only the application context.
  - **Merged manifests** (debug and release): 0 matches for `datatransport|mlkit|gms|firebase|FOREGROUND_SERVICE|
    SystemForegroundService`. The release permissions are INTERNET, CAMERA, PACKAGE_USAGE_STATS,
    POST_NOTIFICATIONS, WAKE_LOCK, RECEIVE_BOOT_COMPLETED and the app's own DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION.
- **Not run:**
  - `../pipeline/bin/loop gate android` (refused by this session's permissions), `loop similar`, `loop audit`,
    `loop lesson list`.
  - The emulator, `adb` and the device smoke pass: **not proven on the emulator.** No "Home shows today's minutes
    after using two apps" check.
  - Nothing ran against real UsageStatsManager events. Still unverified:
    - the event order on real phones (H1 and L6 are reasoned from the docs and the reviewer);
    - SQLCipher opening under R8 in a release build;
    - the 1280x720 analysis frame;
    - the Usage Access deep link per maker.
  - The canvas copy (read refused). Not checked: 360 dp, large font, dark mode, TalkBack.
  - The Kan card and the developer site were not updated.

## Plan 4, phase 2c: PR #9 review fixes, ZXing decode, words rule (feat/issue-10, 2026-12-01)
Commits on top of PR #9 (38a3b9d):
- a541be5: ML Kit dropped; ZXing decode.
- e95de55: AppModel's logic moved into `ui/AppController.kt`, with no behaviour change. It is pure Kotlin over
  `ServerApi` and `Secrets`, so the screen glue is now JVM-tested. AppModel only builds it with Keystore, OkHttp and
  the clock.
- 9fee7a9: the fixes below.
- 9b01728: STATUS.
- 42e4fac: fixes from the independent review of this phase (table below).

Nothing talked to the homelab server; everything is proven with unit tests and fakes.

**Rulings (from the homelab session, on the owner's behalf):**
1. **ZXing instead of ML Kit.**
   - **Decode:** `pairing/QrImage.decode` feeds the CameraX Y plane (pixel stride 1, its row stride, a short last
     row padded) to `MultiFormatReader` with `POSSIBLE_FORMATS = QR_CODE`. CameraX stays.
   - **Draw:** `QrImage.render` now draws the screen's QR too. It uses ZXing `MARGIN 0` plus our own 4-module quiet
     zone. Before, ZXing added its own border on top of ours.
   - **Tests:** `QrImageTest` decodes the app's own rendered QR from a tight Y plane, from padded rows, and from a
     plane whose last row is short. A blank frame gives null.
   - **Merged manifest grep:** debug and release, both merge outputs, after `processDebugManifest
     processReleaseManifest`:
     ```
     $ grep -c -E "datatransport|JobInfoSchedulerService|AlarmManagerSchedulerBroadcastReceiver|mlkit|gms" <4 files>
     app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml:0
     app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml:0
     app/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml:0
     app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml:0
     ```
     The release manifest's only components are `androidx.camera.core.impl.MetadataHolderService`,
     `androidx.startup.InitializationProvider` and `androidx.profileinstaller.ProfileInstallReceiver`. Its
     permissions are INTERNET, CAMERA and the app's own DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION.
     `:app:dependencies --configuration releaseRuntimeClasspath` has 0 lines matching
     `mlkit|play-services|datatransport|firebase`.
   - The phase 2b worry about `ACCESS_NETWORK_STATE` and an Android 14 JobScheduler crash went away with ML Kit.
2. **Typed words are refused on any account with no check, empty accounts included** (web `rootTrust.ts`).
   - **Rule:** `WordsRule.FirstDevice` and its typed path are deleted. `WordsRule.decide(root, check)` no longer
     takes a device count. `acceptWords` keeps only words that open the check and never writes one.
   - **Screen:** on an empty account, Enter words shows only "I don't have words yet: make new ones" (and Back).
     `Screen.EnterWords.takesTypedWords` decides this, and `NavTest` tests it.
   - **Tests changed because the brief ordered it:**
     - `WordsRuleTest.anEmptyAccountTakesTheWordsAndWritesTheCheck` became `typedWordsAreRefusedOnAnEmptyAccountToo`.
     - `AccountFlowsTest.anEmptyAccountTakesTypedWordsToo` became `anEmptyAccountRefusesTypedWordsAndStoresNothing`.
     - `theFirstDeviceOfAnEmptyAccountKeepsTheWordsAndWritesTheCheck` was deleted.
     - `firstDeviceWordsAreRefusedWhenAnotherRootWroteTheCheckMeanwhile` became
       `wordsTypedOnAnEmptySnapshotAreRefusedEvenIfACheckAppearedMeanwhile`, now expecting `no_account_check`.
     - The device-count variants of the `WordsRule` unit tests were merged, because the count is no longer an input.
     - The `finishFirst()` helper, used by four unrelated tests, now goes fresh words → finish instead of typing
       words.

**Review findings (PR #9 independent review):**
1. **Pairing ran forever in the background.**
   - **Leaving the foreground:** `MainActivity.onStop` calls `AppController.onStop(isChangingConfigurations)`. A
     showing code (claimed or not) is cancelled and the screen goes back to Starting, so no stale code is left in
     Recents. `onStart` then shows a fresh code. A rotation keeps the pairing.
   - **Not stopped on ON_STOP:**
     - comparing the digits (no calls are made then);
     - collecting the root (seconds long, and the one-time token must not be lost mid-answer);
     - Finishing.
   - **Cap:** `NewDeviceDriver` caps a session at 10 minutes. The clock runs from the start until the digits show,
     then again from "They match" until the root arrives. The cap is checked inside the network-retry loops too.
     Past it the driver shows `State.Expired` ("Code expired" / "Show a new code") and `run()` returns null.
   - **Tests:**
     - On virtual time, 1 hour with no claim: `pairCreate` stops growing after the cap, and the state is `Expired`.
     - The same with the server unreachable.
     - Controller: ON_STOP, then an hour passes with 0 creates and 0 polls, and ON_START gives a new code.
     - Controller: rotation keeps the code.
     - Controller: 11 minutes leads to `ShowCode(Expired)`.
2. **Cancel during the finishing step left an account behind Welcome.**
   - **Finishing screen:** once the driver returns, the screen is `Screen.Finishing`, with no Cancel and Back as
     Stay. The join runs under `NonCancellable`.
   - **No wipe:** `showCode()` resumes instead of pairing when a root is stored (it routes through `start()`).
     `joinedByPairing` refuses to `secrets.clear()` a stored root (`account_on_phone`).
   - **Tests:**
     - A pairing is held mid-`joinedByPairing` (`me` gated). Back and ON_STOP keep Finishing. Then the "process" is
       cancelled. A new controller starts on Home and resumes, so the device is registered. Its `showCode()` wipes
       nothing and creates no code.
     - `showCode` with a stored account goes to Home with 0 creates.
     - Flows: the join refuses to wipe a stored account.
3. **Unconfirmed words survived a sign-in again.**
   - **Back to the words:** after `signInAgain`, a pending account goes back to ShowWords. `signInAgain` registers
     no device while words are pending; the quiz's `finish` does that.
   - **Sharing blocked:** `AccountFlows.rootToShare()` refuses `words_pending`, and approve uses it. A claim is
     refused before it starts, so the other device isn't left waiting.
   - **Tests:**
     - Create, then a 401 during the quiz, then Sign in again: the screen is ShowWords with the same words, and there
       are 0 devices.
     - A claim while pending makes 0 `pairClaim` calls.
     - Flows: `rootToShare` is refused while pending and works after `finish`. Sign in again registers nothing.
4. **Minors:**
   - **`Api.register`:** the logout catches `ApiError` only. Test: a cancel during the logout is no longer swallowed.
   - **`signedOut()`:** `secrets.remove` is wrapped in `runCatching`. Test: a failing remove still gives
     Sign in again, with no crash.
   - **`resume()` MISMATCH:** Home shows a plain note ("This phone's key doesn't match your account … remove this
     phone in Devices, then add it again"). Test.
   - **`Http`:** `followRedirects(false)` and `followSslRedirects(false)` are set on the client it actually uses
     (`client.newBuilder()`). Reply bodies over 1 MB are `bad_reply`, read without buffering past the cap.
     - Test: the redirect flags. FakeWire is an application interceptor, so a real 302 can't be shown.
     - Test: a reply of 1 MB + 2 bytes is refused, and one of exactly 1 MB is read.
   - **QR caption:** once claimed it says "Another device is using this code. Wait for the numbers." The state has
     a `claimed` flag, set when the claim is seen. Driver test.
   - **Progress indicators:** all of them are `Busy()`, with the content description "Working, please wait". Not
     unit-tested (Compose).

**Test order (red first):**
- After the tests were written, and with only compile stubs in main (names, no behaviour),
  `./gradlew --offline --max-workers=2 testDebugUnitTest` gave `166 tests completed, 22 failed`. The 22:
  - **AccountFlowsTest:**
    - `wordsTypedOnAnEmptySnapshotAreRefusedEvenIfACheckAppearedMeanwhile` (was `bad_words`);
    - `anEmptyAccountRefusesTypedWordsAndStoresNothing`;
    - `aPairingJoinRefusesToWipeAStoredAccount`;
    - `noRootIsSharedWhileTheWordsArePending`;
    - `signingInAgainWithPendingWordsRegistersNoDevice`.
  - **WordsRuleTest:** `typedWordsAreRefusedOnAnEmptyAccountToo` (was `FirstDevice`).
  - **OlsApiTest:**
    - `redirectsAreNeverFollowed`;
    - `aCancelDuringTheRegisterLogoutIsNotSwallowed`;
    - `aReplyOverOneMegabyteIsRefused`.
  - **PairingDriversTest:**
    - `theShownCodeSaysWhenItWasClaimed`;
    - `anUnreachableServerStillStopsAfterTenMinutes` (329 calls, then 2129);
    - `aCodeNobodyClaimsExpiresAfterTenMinutesAndStopsCallingTheServer` (22 creates, then 142).
  - **AppControllerTest:**
    - `theFinishingStepCannotBeCancelledAndACutOffJoinResumesWithoutAWipe` (was `ShowCode(Collecting)`);
    - `showCodeWithAnAccountStoredResumesInsteadOfPairing`;
    - `noClaimOrApproveWhileTheWordsArePending`;
    - `leavingTheForegroundStopsTheCodeAndComingBackShowsAFreshOne` (1 create, then 120);
    - `pendingWordsSurviveASignInAgain` (went to Home);
    - `aResumeThatFindsAnotherRootsCheckSaysSo`;
    - `aFailedTokenRemovalOnSignOutDoesNotCrash`;
    - `tenMinutesWithoutAClaimSaysTheCodeExpired`.
  - **NavTest:**
    - `anEmptyAccountTakesNoTypedWords`;
    - `backStaysWhileAJoinIsFinishing`.
- **Seen green before any fix:**
  - `rotatingTheScreenKeepsThePairing` (a guard for the new ON_STOP code);
  - `QrImageTest`'s three decode tests. The first run failed at compile, because `QrImage` didn't exist. Once it
    existed they passed at once; the render test was red until the double quiet zone was fixed.
- **One test of mine was wrong:** after the fixes, the Finishing test asserted `secrets.cleared == 0`. The join's
  own first clear, of an empty store, counts too. It now asserts that `showCode()` adds no clear.
- **Three claims no test pinned yet.** Tests were added for each, then each was seen red with its protection
  removed by a temporary edit (`23 tests completed, 3 failed`), and the edits were reverted:
  - `clearingTheModelMidFinishStillStoresTheJoin`: NonCancellable replaced by `coroutineScope`.
  - `aJoinThatNeverArrivesStopsPollingTenMinutesAfterConfirm`: the deadline after confirm set to `Long.MAX_VALUE`.
  - `approveIsRefusedWhileTheWordsArePending`: approve sent the stored root directly.

### Phase 2c review (android-reviewer on 38a3b9d..9b01728)
No high findings. Each accepted fix has a regression test that was seen red first (`173 tests completed, 5 failed`,
then `174 tests completed, 1 failed` for the M1 side note).

| Finding | Label | Why / fix |
|---|---|---|
| M1 a finishing step that fails after storing the root (e.g. 429 on `me`) showed a cancellable error, so Cancel led to Welcome with an account stored | accepted | Any failure after the root is kept now resumes: `start()` goes to Home and finishes in the background, and a 401 there asks for the password. Unlinked or account_changed still wipe and go to Welcome. A failure with nothing kept still shows "Start again". Test |
| M1 side note: Sign in again with no user id yet (a join cut off before `me`) accepted any account | accepted | The stored email guards when there is no user id. Test |
| M2 the key-mismatch note was lost after Devices → Back, set only if Home was showing, and never set by a pairing join | accepted | `homeNote` is kept and applied to every Home; a join that ends in MISMATCH sets it; it is cleared when the account leaves the phone. Two tests |
| L1 a non-Reader ZXing exception, or the `require`, would throw on the camera thread | accepted | `decode` returns null for a bad shape and catches RuntimeException; the analyzer catches too. Fuzz test (200 random frames plus bad shapes) |
| L2 "no stale code in Recents" overpromises | accepted (comment) | The comment now says the thumbnail may remain; it is harmless, because nothing answers for that code. ShowCode is not made FLAG_SECURE |
| L3 the claiming side (TypeCode/Scan busy) still retries in the background, forever on network loss | rejected for now | Outside this brief, which covers the new device. The claimer is a signed-in device waiting on purpose, and Back stops it. Follow-up: give `ClaimerDriver` the same session cap |
| L4 an account with devices but no check still showed a words field that can only fail | accepted | `EnterWords.takesTypedWords` is true only with a check. Otherwise the screen offers "Use another device instead", or fresh words on an empty account. Test |
| Advisor: the KEY_MISMATCH copy named a Devices "remove" action the app doesn't have | accepted | The copy now says "Remove this phone from your account" without naming a screen |

**Checks (this session, `--offline --max-workers=2`, after the last code commit 42e4fac):**
- **Passing:** `./gradlew --continue testDebugUnitTest lintDebug assembleDebug check assembleRelease
  assembleDebugAndroidTest processDebugManifest processReleaseManifest` ended with
  `BUILD SUCCESSFUL in 4m 5s` (unfiltered tail).
  - It runs 174 JVM tests, 0 failures. New suites: AppControllerTest (15), QrImageTest (5). Changed suites:
    AccountFlowsTest (24), PairingDriversTest (11), OlsApiTest (15), NavTest (9), WordsRuleTest (3).
  - `lint-results-debug.txt` has 0 errors and 5 warnings (OldTargetApi, DataExtractionRules, 3× UseKtx in
    SecretStore), none in files this phase changed.
  - The manifest grep above was re-run on these outputs: still 0 in all four files.
- **An earlier full run printed "What went wrong", cause not seen:** the first full run, before the review fixes,
  printed it and my filter cut the cause. The next run started a new daemon and passed. That fits a daemon that
  died, but it is a guess. It has not recurred.
- **Not run:**
  - `../pipeline/bin/loop gate android` (refused by this session's permissions, tried again in this session).
  - `loop similar`.
  - The emulator, `adb` and the device smoke pass. Not expected in this run.
  - The ZXing scanner has never read a real camera frame; only synthetic Y planes on the JVM.
  - ON_STOP/ON_START has not been seen on a device.
  - The plan's three walkthroughs.
  - `loop audit`, `loop lesson list`, the Kan card and the developer site.
- **Not unit-tested:**
  - The Compose screens: the Finishing page, the Expired copy, the claimed caption, `Busy()` semantics and the
    empty-account words page.
  - `MainActivity`'s onStart/onStop wiring.
  - The scanner's frame plumbing in `QrScanner.kt`.
- **Housekeeping:** a stray `../mlkit-removal.patch` (a temporary diff, used while checking which appcompat ML Kit
  pulled in) is in the parent folder of this worktree. Deleting it there was refused.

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
  - **Sign in with email + words** (R-P3-6). As built in 2b, an empty account could type words (first device) or
    get fresh ones. **Since 2c, ruling 2:** it gets fresh words only.
  - **Sign in again:** after a 401 the root and device are kept, and the device is re-bound. `at` comes from server
    time, strictly above the last one sent, and is stored before the call.
  - **Unlinked device:** everything is wiped and the app returns to Welcome.
  - **`409 already_registered`:** adopted only when the current device's `boxPub` is ours.
  - **Account check:** written only for trusted roots: pairing or a new account (2c dropped the typed first device).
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
  - Devices: list, Scan a code (CameraX + ML Kit; ZXing since 2c), Type a code. Then Check the numbers, then add.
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
- ~~First device check to run: a QR scan watching logcat for a datatransport `SecurityException`.~~ Moot since
  2c (no ML Kit). The first device check is now a real ZXing scan of a phone showing a code.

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
| M5 ML Kit telemetry; possible Android 14 crash without ACCESS_NETWORK_STATE | closed by ruling 1 (2c) | ML Kit removed; ZXing decodes |
| M6 the scanner dies after a foreign QR | accepted | `onCode` returns false to keep scanning. Not tested (device only) |
| M7 camera bound after leaving; no back camera crashes | accepted | Disposed flag before binding, front camera fallback, bind failures fall back to typing. Not tested |
| M8 Back during a busy step | accepted | Back waits while a step is talking to the server |
| M9 words in screenshots, Recents, keyboard learning | accepted | FLAG_SECURE on word screens; quiz fields are password type. Not checked on a device |
| L1 Keystore reads on the main thread | accepted | Email cached at start; token reads moved into the IO steps |
| L2 Back swallowed on Welcome | accepted | Back leaves the app on Welcome and Home |
| L3 keyboard covers buttons | accepted | `imePadding()` on every page. Not checked on a device |
| L4 copy: "other devices safe"; raw reason codes; 401 in pairing; no live region | accepted | Copy fixed; `PairingFailed.plain`; 401 → Sign in again; live-region errors |
| L5 a network drop on rotation ends pairing; polling in background | first accepted, second rejected for now | Rotation retries. Background polling: fixed in 2c (ON_STOP cancels, 10-minute cap) |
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
