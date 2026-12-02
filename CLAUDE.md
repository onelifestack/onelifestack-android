# OneLifeStack (applicationId com.onelifestack.app; Kotlin package com.onelifestack.android)
Workspace rules: ../CLAUDE.md. Work through the `android-pipeline` skill.
- Done = `../pipeline/bin/loop gate android` passes, plus a device smoke pass.
- Rules live in pure Kotlin (Engine) with a test first. Bug fixes start with a failing test.
- No network, account, analytics or ads without the owner. Permissions: `allowedPermissions` in app/build.gradle.kts.
- 360 dp, touch targets >= 44 dp, text >= 12 sp, light and dark, large font.
- New lesson: `../pipeline/bin/loop lesson propose ...` (the owner approves).
## Where we left off
Plan 4 phase 5 (feat/issue-17, stacked on #15/#18): reminders engine (the web's, plus the phone rule), notifications with Done/Snooze/Skip writing synced reminder_events, and the Home, Screen time, app detail, Reminders, Devices and Settings screens. JVM-tested only: adb, the emulator and `loop gate` were refused to the worker, so nothing has run on a device. PR #19 review fixes done (STATUS.md "PR #19 review fixes": no network under the reminder lock, changed-fields-only saves, boot re-arm, App lock cover + FLAG_SECURE); still no gate, zipalign or device run. Owner items in STATUS.md "Waiting for the owner". Resume from STATUS.md.
