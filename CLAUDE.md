# OneLifeStack (applicationId com.onelifestack.app; Kotlin package com.onelifestack.android)
Workspace rules: ../CLAUDE.md. Work through the `android-pipeline` skill.
- Done = `../pipeline/bin/loop gate android` passes, plus a device smoke pass.
- Rules live in pure Kotlin (Engine) with a test first. Bug fixes start with a failing test.
- No network, account, analytics or ads without the owner. Permissions: `allowedPermissions` in app/build.gradle.kts.
- 360 dp, touch targets >= 44 dp, text >= 12 sp, light and dark, large font.
- **This repository is public.** Web reference (the private onelifestack-app: plans, specs, the web's reminder rules
  and screens) goes in a local, git-ignored copy at `docs/vendor/onelifestack-app/` (refresh it from onelifestack-app
  `develop`); never commit it, and nothing else from that repo, nor machine names, IPs or SSH details.
- New lesson: `../pipeline/bin/loop lesson propose ...` (the owner approves).
## Where we left off
2026-12-28: My Digital Wellbeing 1.0.0 is in closed testing on Play. Its Android TV version waits for a check on a real TV
(postponed by the owner); the store pictures and TV wording are merged (#69, #70). See the top two sections of STATUS.md.

2026-12-08: the #25 device passes are ALL PASS on the homelab emulator and the OnePlus 7T, on develop cf76557 (PR #38 merged: unlink → wellbeing signed out, the main app asks to sign in again). The results table is at the top of STATUS.md. Phase 2b (#13, #15, #19, #23, #25) is done. **Start from STATUS.md "Resume here"**: it lists the owner decisions and launch items, and what comes next (#40, then #39, #37, #35, #34).

feat/issue-24, issue #33: the owner's five rulings on PR #31's review (turn-on keeps never-synced history, the
notices fit at font 2.0, paged prune, delete always offered and answers, notice kinds) plus their review fixes.
JVM and Robolectric Compose tests pass; gate refused; device check is #25's. PR #31 body text is in STATUS.md. 2026-12-07: develop merged (#26, #27, #30); `everSynced` = accepted push or
cursor (review row 6 fixed); unit tests wellbeing 370, app 476, core 82.
feat/issue-24 (from develop): wellbeing sync edges. Delete everything in Settings; 401 `device_unlinked` (API or
refresh, holder too) erases, sync off, notice; bare 404 checks the device list; the retention outbox is pruned;
Robolectric in :wellbeing. JVM tests and lint pass. Gate, emulator and the 360 dp/font 2.0/TalkBack checks were not
run. See STATUS.md.
feat/issue-23 (from develop): p2b Task 4. The main app's `HandoverProvider` (signature-checked `call()`) hands screen
time and reminders to My Digital Wellbeing. The wellbeing app imports once (idempotent) and tells it, then the main
app hides Screen time/Reminders and stops its alarms. One notification per slot, including after a main-app
reinstall. JVM and Robolectric tests, lint and assemble pass. Emulator pass and `loop gate` not run (refused), so the
issue stays open. Then #32: the controller's rulings on PR #30's review (sync gap said and offered, reminders fail
open, main-app screens react, re-import, import off Home with keyset paging, CI Robolectric cache) plus the review of
those fixes. PR says "Refs #23"; the emulator pass is owed under #25. See STATUS.md.
2026-12-07: develop merged (#26, #27); the wellbeing app tells the main app at once when its sync turns on
or off (`Handover.SYNC`); a reinstalled wellbeing app leaves the main app's reminders on until it imports again
(mark vs `firstInstallTime`). Unit tests pass (app 476, wellbeing 330, core 81); lint and the emulator not run.
feat/issue-20 (from develop, develop merged in incl. #26; PR #27): existing installs left on UTC by the skipped starters are
repaired at app start and before every job reminder check (`zoneThenTick`, JVM-tested in both apps; `JobWiringTest`
pins `remindersNow` to it; seen to fail with the call removed), and re-armed;
the main app's twin is fixed the same way. Wellbeing never guesses the zone while signed in with sync on (owner
ruling; the account's zone wins). Unit tests and lint pass (last at 713567a1); gate and `loop similar` not run (refused); the emulator
pass is owed, run with the device passes (#25). Open for the owner: a pre-sync guess still goes up at first join. See STATUS.md.
feat/issue-21 (from develop): My Digital Wellbeing's website in `wellbeing/site/` (`build.py`, as My Battery's) and
`scripts/publish-wellbeing-site.sh`; not published. PR #26 fixes done: "Before publishing" checklist in the site's
README (android #24, desktop #33, release URLs, `/app/`), `WEB_APP = ""`, hero visible without JS/motion, contrast
read from `site.css`, "No ads" not "free". Never built here (Python refused), no screenshots (device pass #25).
feat/issue-16 (from develop): wellbeing reminders follow the phone's zone when the starters are skipped (onboarding
end + first save set it; zone line on Reminders). Installs onboarded before it stayed on UTC until a reminder save:
fixed by feat/issue-20.
feat/issue-11 (= feat/issue-9 + fixes): the PR #10 review fixes (token holder off main, refresh cool-down, token
writes under the refresh lock, busy sign-in screen, failed store → "Sign in again", pending TTL 15 min). It
fast-forwards PR #10. JVM and Robolectric tests pass; there's no device pass yet. See STATUS.md.
feat/issue-9 (from develop): phase 1b, sign in through accounts once per phone. New `:account` module (PKCE
`SignIn`, serialised-refresh `TokenHolder`, AIDL `AccountService`/`AccountClient` for the other apps); the app's
password and pairing sign-in are gone, Welcome opens the browser. JVM-tested (Robolectric added, owner's yes
pending); device pass not run (needs an account; adb refused). Next: the needs-owner items in STATUS.md.
feat/issue-7 (from develop): Screen time lists one row per app name (`Insights.appKey`/`sameApp`, web
fix/st-small-three); the app's page and a category change cover every id of the app. JVM-tested; CI is the gate.
feat/issue-4 (from develop): the onboarding zone guess (`zoneIfUnset`) now carries the lowest HLC, so a real zone
synced in later wins (as web #776); JVM-tested, CI is the gate. Earlier:
feat/issue-1 (from develop): `ReminderProofTest` (androidTest: a reminder fires, Done/Skip through the real receiver write synced reminder_events; fired elsewhere posts nothing) runs only on CI's emulator job, never locally (adb/emulator refused to the worker); plus the PR #21 review minors (parallel announces, App lock held gate across a recreate, "deleted on another device" on save). Local: unit tests, lint, assembleRelease pass. Still never run here: `loop gate` (refused), zipalign, any emulator or phone run; phase 5's screens are JVM-tested only. Next: read the PR's CI emulator report (ReminderProofTest 5 run, 0 skipped); owner items (debug SERVER_URL hostname in the public repo) in STATUS.md. Resume from STATUS.md.
